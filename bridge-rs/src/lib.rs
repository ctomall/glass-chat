use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;
use qrcode::render::svg;
use qrcode::QrCode;
use serde_json::{json, Value};
use std::collections::VecDeque;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex, OnceLock};
use whatsapp_rust::prelude::*;
use whatsapp_rust::waproto::whatsapp as wa;

mod bridge;

/// Ring buffer of library log lines, shown in the app's diagnostics panel.
/// Without this the bridge fails silently and the UI can only guess.
struct LogSink {
    lines: Mutex<VecDeque<String>>,
}

impl log::Log for LogSink {
    fn enabled(&self, _metadata: &log::Metadata) -> bool {
        true
    }

    fn log(&self, record: &log::Record) {
        let line = format!(
            "[{}] {}: {}",
            record.level(),
            record.target(),
            record.args()
        );
        if let Ok(mut guard) = self.lines.lock() {
            guard.push_back(line);
            while guard.len() > 300 {
                guard.pop_front();
            }
        }
    }

    fn flush(&self) {}
}

static LOG_SINK: OnceLock<&'static LogSink> = OnceLock::new();

pub(crate) fn log_sink() -> &'static LogSink {
    LOG_SINK.get_or_init(|| {
        let sink: &'static LogSink = Box::leak(Box::new(LogSink {
            lines: Mutex::new(VecDeque::new()),
        }));
        let _ = log::set_logger(sink);
        log::set_max_level(log::LevelFilter::Info);
        sink
    })
}

fn recent_logs(limit: usize) -> Vec<String> {
    let guard = log_sink().lines.lock().unwrap();
    guard.iter().rev().take(limit).rev().cloned().collect()
}

const INDEX_HTML: &str = include_str!("../../server/public/index.html");
const APP_JS: &str = include_str!("../../server/public/app.js");
const STYLE_CSS: &str = include_str!("../../server/public/style.css");
const MANIFEST: &str = include_str!("../../server/public/manifest.webmanifest");
const ICON_SVG: &str = include_str!("../../server/public/icon.svg");

mod persist;
mod qr_png;

pub(crate) struct ReactionEntry {
    pub msg_id: String,
    pub emoji: String,
    pub from: String,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
pub(crate) struct Msg {
    pub(crate) id: String,
    pub(crate) chat: String,
    pub(crate) from: String,
    pub(crate) from_me: bool,
    pub(crate) text: String,
    pub(crate) ts: u64,
    pub(crate) name: Option<String>,
    pub status: String,
    pub reactions: Vec<String>,
    pub media: Option<String>,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
pub(crate) struct ChatEntry {
    pub jid: String,
    pub name: Option<String>,
    pub ts: u64,
}

pub(crate) struct Settings {
    pub ghost: bool,
    pub hide_ticks: bool,
    pub hide_typing: bool,
}

pub(crate) struct BridgeState {
    status: String,
    qr: Option<String>,
    net: String,
    messages: Vec<Msg>,
    pub chats: Vec<ChatEntry>,
    pub settings: Settings,
    pub media: std::collections::HashMap<String, (Vec<u8>, String)>,
    pub store: Option<std::sync::Arc<persist::Store>>,
    pub demo_group: Option<String>,
    pub data_dir: String,
}

static STATE: OnceLock<Arc<Mutex<BridgeState>>> = OnceLock::new();
static STORE_KEY: OnceLock<Vec<u8>> = OnceLock::new();
static CLIENT: OnceLock<Arc<Mutex<Option<Arc<Client>>>>> = OnceLock::new();
pub(crate) static RUNTIME: OnceLock<tokio::runtime::Handle> = OnceLock::new();

pub(crate) fn state() -> Arc<Mutex<BridgeState>> {
    STATE
        .get_or_init(|| {
            Arc::new(Mutex::new(BridgeState {
                status: "idle".to_string(),
                qr: None,
                net: "probing".to_string(),
                messages: Vec::new(),
                chats: Vec::new(),

                media: std::collections::HashMap::new(),
                store: None,
                demo_group: None,
                data_dir: String::new(),
                settings: Settings {

                    ghost: false,

                    hide_ticks: false,

                    hide_typing: false,

                },
            }))
        })
        .clone()
}

pub(crate) fn client_slot() -> &'static Arc<Mutex<Option<Arc<Client>>>> {
    CLIENT.get_or_init(|| Arc::new(Mutex::new(None)))
}

fn http(stream: &mut TcpStream, status: u16, content_type: &str, body: &[u8]) {
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        404 => "Not Found",
        _ => "Error",
    };
    let head = format!(
        "HTTP/1.1 {} {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
        status,
        reason,
        content_type,
        body.len()
    );
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(body);
}

fn json_reply(stream: &mut TcpStream, status: u16, value: Value) {
    let body = serde_json::to_vec(&value).unwrap_or_default();
    http(stream, status, "application/json; charset=utf-8", &body);
}

fn query_param(path: &str, key: &str) -> Option<String> {
    let query = path.split_once('?')?.1;
    for pair in query.split('&') {
        let (name, value) = pair.split_once('=').unwrap_or((pair, ""));
        if name == key {
            return Some(
                value
                    .replace("%40", "@")
                    .replace("%3A", ":")
                    .replace("%2F", "/"),
            );
        }
    }
    None
}

/// Reads one HTTP request: headers first, then whatever Content-Length promises.
/// A single `read()` is not enough — the body can arrive in a later packet.
fn read_request(stream: &mut TcpStream) -> Option<String> {
    let mut buf: Vec<u8> = Vec::new();
    let mut chunk = [0u8; 4096];
    loop {
        let read = stream.read(&mut chunk).ok()?;
        if read == 0 {
            break;
        }
        buf.extend_from_slice(&chunk[..read]);
        if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            let header_end = pos + 4;
            let head = String::from_utf8_lossy(&buf[..pos]).to_lowercase();
            let mut need = 0usize;
            for line in head.lines() {
                if let Some(value) = line.strip_prefix("content-length:") {
                    need = value.trim().parse().unwrap_or(0);
                }
            }
            while buf.len() < header_end + need {
                let read = stream.read(&mut chunk).ok()?;
                if read == 0 {
                    break;
                }
                buf.extend_from_slice(&chunk[..read]);
            }
            break;
        }
        if buf.len() > 64 * 1024 {
            break;
        }
    }
    if buf.is_empty() {
        return None;
    }
    Some(String::from_utf8_lossy(&buf).to_string())
}

/// Serves a web asset from `<data_dir>/web` when the APK unpacked one, falling
/// back to the copy compiled into the library. Disk-first means UI changes ship
/// with a quick APK repackage instead of a full Rust rebuild.
fn serve_asset(
    stream: &mut TcpStream,
    shared: &Arc<Mutex<BridgeState>>,
    name: &str,
    content_type: &str,
    embedded: &'static str,
) {
    let dir = shared.lock().unwrap().data_dir.clone();
    if !dir.is_empty() {
        let path = std::path::Path::new(&dir).join("web").join(name);
        if let Ok(bytes) = std::fs::read(&path) {
            http(stream, 200, content_type, &bytes);
            return;
        }
    }
    http(stream, 200, content_type, embedded.as_bytes());
}

fn handle(stream: &mut TcpStream, shared: &Arc<Mutex<BridgeState>>) {
    let Some(text) = read_request(stream) else {
        return;
    };
    let mut lines = text.lines();
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("GET");
    let path = parts.next().unwrap_or("/");

    if let Some(rest) = path.strip_prefix("/api/media/") {
        let id = rest.split('?').next().unwrap_or("").to_string();
        let found = shared.lock().unwrap().media.get(&id).cloned();
        match found {
            Some((bytes, mime)) => http(stream, 200, &mime, &bytes),
            None => json_reply(stream, 404, json!({ "error": "no media" })),
        }
        return;
    }

    if method == "POST" && path.starts_with("/api/send") {
        let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
        let body = &text[body_start..];
        let parsed: Value = serde_json::from_str(body).unwrap_or(json!({}));
        let to = parsed.get("to").and_then(|v| v.as_str()).unwrap_or("");
        let content = parsed.get("text").and_then(|v| v.as_str()).unwrap_or("");
        if to.is_empty() || content.is_empty() {
            return json_reply(stream, 400, json!({ "error": "to and text required" }));
        }
        let jid: Jid = to.parse().expect("jid");
        let text_owned = content.to_string();
        let mentions: Vec<String> = parsed
            .get("mentions")
            .and_then(|v| v.as_array())
            .map(|items| {
                items
                    .iter()
                    .filter_map(|item| item.as_str())
                    .map(|value| {
                        if value.contains('@') {
                            value.to_string()
                        } else {
                            format!("{value}@s.whatsapp.net")
                        }
                    })
                    .collect()
            })
            .unwrap_or_default();
        log::info!(
            "send to {to}: {} chars, {} mention(s)",
            text_owned.chars().count(),
            mentions.len()
        );
        let client = client_slot().lock().unwrap().clone();
        let Some(client) = client else {
            return json_reply(stream, 400, json!({ "error": "not connected" }));
        };
        if let Some(handle) = RUNTIME.get() {
            handle.spawn(async move {
                if mentions.is_empty() {
                    let _ = client.send_text(jid, text_owned).await;
                } else {
                    // Real mention: the recipient is notified and the name is
                    // highlighted on their client.
                    let mut context = wa::ContextInfo::default();
                    context.mentioned_jid = mentions;
                    let message = wa::Message::text_with_context(text_owned, context);
                    let _ = client.send_message(jid, message).await;
                }
            });
        }
        return json_reply(stream, 200, json!({ "ok": true }));
    }

    match path.split('?').next().unwrap_or("/") {
        "/api/health" => json_reply(stream, 200, json!({ "ok": true })),
        "/api/session" => {
            let snapshot = shared.lock().unwrap();
            json_reply(
                stream,
                200,
                json!({
                    "session": {
                        "id": "me",
                        "status": snapshot.status,
                        "hasQr": snapshot.qr.is_some(),
                        "storeBytes": std::fs::metadata(format!("{}/wa_mobile.db", snapshot.data_dir)).map(|m| m.len()).unwrap_or(0),
                        "linked": std::path::Path::new(&format!("{}/linked", snapshot.data_dir)).exists(),
                        "storeMode": if snapshot.store.as_ref().map(|s| s.encrypted()).unwrap_or(false) { "encrypted" } else { "plain" },
                        "storeKind": if snapshot.store.is_some() { "sqlite" } else { "memory" },
                        "net": snapshot.net,
                        "me": match client_slot().lock().unwrap().clone().and_then(|c| c.pn()) {
                            Some(jid) => {
                                let text = jid.to_string();
                                let number = text.split('@').next().unwrap_or(text.as_str()).to_string();
                                json!({ "id": text, "number": number, "name": Value::Null })
                            }
                            None => Value::Null,
                        },
                    },
                    "chats": snapshot.chats.len(),
                    "messages": snapshot.messages.len(),
                }),
            )
        }
        "/api/qr.svg" => {
            let qr = shared.lock().unwrap().qr.clone();
            match qr {
                Some(code) => match QrCode::new(code.as_bytes()) {
                    Ok(qr) => {
                        let image = qr
                            .render::<svg::Color>()
                            .min_dimensions(320, 320)
                            .quiet_zone(true)
                            .build();
                        http(
                            stream,
                            200,
                            "image/svg+xml; charset=utf-8",
                            image.as_bytes(),
                        );
                    }
                    Err(_) => json_reply(stream, 400, json!({ "error": "qr encode failed" })),
                },
                None => json_reply(stream, 409, json!({ "error": "no qr" })),
            }
        }
        "/api/settings" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let mut guard = shared.lock().unwrap();
                if let Some(value) = parsed.get("ghost").and_then(|v| v.as_bool()) {
                    guard.settings.ghost = value;
                }
                if let Some(value) = parsed.get("hideTicks").and_then(|v| v.as_bool()) {
                    guard.settings.hide_ticks = value;
                }
                if let Some(value) = parsed.get("hideTyping").and_then(|v| v.as_bool()) {
                    guard.settings.hide_typing = value;
                }
                let ghost = guard.settings.ghost;
                let settings = json!({
                    "ghost": guard.settings.ghost,
                    "hideTicks": guard.settings.hide_ticks,
                    "hideTyping": guard.settings.hide_typing,
                });
                drop(guard);
                if let (Some(handle), true) = (RUNTIME.get(), ghost) {
                    if let Some(client) = client_slot().lock().unwrap().clone() {
                        handle.spawn(async move {
                            let _ = client.presence().set_unavailable().await;
                        });
                    }
                }
                return json_reply(stream, 200, json!({ "settings": settings }));
            }
            let guard = shared.lock().unwrap();
            let current = json!({
                "ghost": guard.settings.ghost,
                "hideTicks": guard.settings.hide_ticks,
                "hideTyping": guard.settings.hide_typing,
            });
            drop(guard);
            return json_reply(stream, 200, json!({ "settings": current }));
        }
        "/api/typing" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let chat = parsed.get("chat").and_then(|v| v.as_str()).unwrap_or("");
                let allowed = !shared.lock().unwrap().settings.hide_typing;
                if allowed && !chat.is_empty() {
                    if let Some(handle) = RUNTIME.get() {
                        if let Some(client) = client_slot().lock().unwrap().clone() {
                            if let Ok(jid) = chat.parse::<Jid>() {
                                handle.spawn(async move {
                                    let _ = client.chatstate().send_composing(&jid).await;
                                });
                            }
                        }
                    }
                }
                return json_reply(stream, 200, json!({ "ok": true }));
            }
        }
        "/api/upload" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let chat = parsed.get("chat").and_then(|v| v.as_str()).unwrap_or("");
                let mimetype = parsed
                    .get("mimetype")
                    .and_then(|v| v.as_str())
                    .unwrap_or("image/jpeg");
                let caption = parsed.get("caption").and_then(|v| v.as_str()).unwrap_or("");
                let kind = parsed
                    .get("kind")
                    .and_then(|v| v.as_str())
                    .unwrap_or("image")
                    .to_string();
                let seconds = parsed
                    .get("seconds")
                    .and_then(|v| v.as_u64())
                    .unwrap_or(1);
                let file_name = parsed
                    .get("name")
                    .and_then(|v| v.as_str())
                    .unwrap_or("file")
                    .to_string();
                let encoded = parsed.get("base64").and_then(|v| v.as_str()).unwrap_or("");
                use base64::Engine as _;
                let bytes = base64::engine::general_purpose::STANDARD
                    .decode(encoded)
                    .unwrap_or_default();
                let client = client_slot().lock().unwrap().clone();
                if bytes.is_empty() {
                    return json_reply(stream, 400, json!({ "error": "empty payload" }));
                }
                if let (Some(client), Some(handle), Ok(jid)) =
                    (client, RUNTIME.get(), chat.parse::<Jid>())
                {
                    let mimetype = mimetype.to_string();
                    let caption = caption.to_string();
                    handle.spawn(async move {
                        let media_type = match kind.as_str() {
                            "audio" => whatsapp_rust::download::MediaType::Audio,
                            "document" => whatsapp_rust::download::MediaType::Document,
                            _ => whatsapp_rust::download::MediaType::Image,
                        };
                        let uploaded = client
                            .upload(
                                bytes,
                                media_type,
                                whatsapp_rust::UploadOptions::default(),
                            )
                            .await;
                        let Ok(uploaded) = uploaded else {
                            log::warn!("image upload failed");
                            return;
                        };
                        let mut message = wa::Message::default();
                        if kind == "video" {
                            let mut video = wa::message::VideoMessage::default();
                            video.url = Some(uploaded.url);
                            video.direct_path = Some(uploaded.direct_path);
                            video.media_key = Some(uploaded.media_key.to_vec());
                            video.file_sha256 = Some(uploaded.file_sha256.to_vec());
                            video.file_enc_sha256 = Some(uploaded.file_enc_sha256.to_vec());
                            video.file_length = Some(uploaded.file_length);
                            video.mimetype = Some(mimetype);
                            video.seconds = Some(seconds.max(1) as u32);
                            if !caption.is_empty() {
                                video.caption = Some(caption);
                            }
                            message.video_message =
                                whatsapp_rust::waproto::protobuf::MessageField::some(video);
                        } else if kind == "audio" {
                            let mut audio = wa::message::AudioMessage::default();
                            audio.url = Some(uploaded.url);
                            audio.direct_path = Some(uploaded.direct_path);
                            audio.media_key = Some(uploaded.media_key.to_vec());
                            audio.file_sha256 = Some(uploaded.file_sha256.to_vec());
                            audio.file_enc_sha256 = Some(uploaded.file_enc_sha256.to_vec());
                            audio.file_length = Some(uploaded.file_length);
                            audio.mimetype = Some(mimetype);
                            audio.ptt = Some(true);
                            audio.seconds = Some(seconds.max(1) as u32);
                            message.audio_message =
                                whatsapp_rust::waproto::protobuf::MessageField::some(audio);
                        } else if kind == "document" {
                            let mut document = wa::message::DocumentMessage::default();
                            document.url = Some(uploaded.url);
                            document.direct_path = Some(uploaded.direct_path);
                            document.media_key = Some(uploaded.media_key.to_vec());
                            document.file_sha256 = Some(uploaded.file_sha256.to_vec());
                            document.file_enc_sha256 = Some(uploaded.file_enc_sha256.to_vec());
                            document.file_length = Some(uploaded.file_length);
                            document.mimetype = Some(mimetype);
                            document.file_name = Some(file_name.clone());
                            document.title = Some(file_name.clone());
                            message.document_message =
                                whatsapp_rust::waproto::protobuf::MessageField::some(document);
                        } else {
                            let mut image = wa::message::ImageMessage::default();
                            image.url = Some(uploaded.url);
                            image.direct_path = Some(uploaded.direct_path);
                            image.media_key = Some(uploaded.media_key.to_vec());
                            image.file_sha256 = Some(uploaded.file_sha256.to_vec());
                            image.file_enc_sha256 = Some(uploaded.file_enc_sha256.to_vec());
                            image.file_length = Some(uploaded.file_length);
                            image.mimetype = Some(mimetype);
                            if !caption.is_empty() {
                                image.caption = Some(caption);
                            }
                            message.image_message =
                                whatsapp_rust::waproto::protobuf::MessageField::some(image);
                        }
                        match client.send_message(jid, message).await {
                            Ok(_) => log::info!("media sent"),
                            Err(error) => log::warn!("media send failed: {error}"),
                        }
                    });
                }
                return json_reply(stream, 200, json!({ "ok": true }));
            }
        }
        "/api/qr.png" => {
            let text = shared.lock().unwrap().qr.clone();
            match text.and_then(|value| qrcode::QrCode::new(value.as_bytes()).ok()) {
                Some(code) => {
                    let modules = code.width() as u32;
                    let scale = 6u32;
                    let quiet = 4u32;
                    let size = (modules + quiet * 2) * scale;
                    let mut pixels = vec![255u8; (size * size) as usize];
                    for (index, color) in code.to_colors().into_iter().enumerate() {
                        if color != qrcode::Color::Dark {
                            continue;
                        }
                        let x = index as u32 % modules;
                        let y = index as u32 / modules;
                        for dy in 0..scale {
                            for dx in 0..scale {
                                let px = (x + quiet) * scale + dx;
                                let py = (y + quiet) * scale + dy;
                                pixels[(py * size + px) as usize] = 0;
                            }
                        }
                    }
                    let png = crate::qr_png::encode_gray(size, size, &pixels);
                    http(stream, 200, "image/png", &png)
                }
                None => json_reply(stream, 404, json!({ "error": "no qr" })),
            }
        }
        "/api/demo/group" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let jid = parsed
                    .get("jid")
                    .and_then(|v| v.as_str())
                    .unwrap_or("120363000000000001@g.us")
                    .to_string();
                shared.lock().unwrap().demo_group = Some(jid);
                return json_reply(stream, 200, json!({ "ok": true }));
            }
        }
        "/api/demo/qr" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let value = parsed
                    .get("text")
                    .and_then(|v| v.as_str())
                    .unwrap_or("2@demo-qr-preview,DEMO-LINK-CODE-1234567890")
                    .to_string();
                let mut guard = shared.lock().unwrap();
                guard.qr = Some(value);
                guard.status = "qr".to_string();
                return json_reply(stream, 200, json!({ "ok": true }));
            }
        }
        "/api/demo/seed" => {
            if method == "POST" {
                let now = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_secs())
                    .unwrap_or(0);
                let mut guard = shared.lock().unwrap();
                guard.chats = vec![
                    ChatEntry { jid: "8613912345678@s.whatsapp.net".into(), name: Some("阿哲".into()), ts: now - 300 },
                    ChatEntry { jid: "8613800138000@s.whatsapp.net".into(), name: Some("妈妈".into()), ts: now - 7200 },
                    ChatEntry { jid: "120363000000000001@g.us".into(), name: Some("设计组".into()), ts: now - 86400 },
                ];
                let samples = [
                    ("demo-1", "8613912345678@s.whatsapp.net", false, "周五的票买好了", now - 900),
                    ("demo-2", "8613912345678@s.whatsapp.net", true, "几点场？", now - 860),
                    ("demo-3", "8613912345678@s.whatsapp.net", false, "19:40，万达 6 号厅", now - 820),
                    ("demo-4", "8613912345678@s.whatsapp.net", true, "行，我提前半小时到", now - 780),
                    ("demo-5", "8613800138000@s.whatsapp.net", false, "别买太多，冰箱放不下", now - 7000),
                    ("demo-6", "120363000000000001@g.us", false, "收到，我把稿子再顺一遍", now - 86000),
                ];
                guard.messages = samples
                    .iter()
                    .map(|(id, chat, from_me, text, ts)| Msg {
                        id: (*id).to_string(),
                        chat: (*chat).to_string(),
                        from: (*chat).to_string(),
                        from_me: *from_me,
                        text: (*text).to_string(),
                        ts: *ts,
                        name: None,
                        status: if *from_me { "read".to_string() } else { String::new() },
                        reactions: Vec::new(),
                        media: None,
                    })
                    .collect();
                let (messages, chats) = (guard.messages.clone(), guard.chats.clone());
                let store = guard.store.clone();
                drop(guard);
                if let Some(store) = store {
                    store.save(&messages, &chats);
                }
                return json_reply(stream, 200, json!({ "ok": true, "chats": chats.len(), "messages": messages.len() }));
            }
        }
        "/api/group" => {
            let jid_text = query_param(path, "jid").unwrap_or_default();
            let client = client_slot().lock().unwrap().clone();
            let mut body = json!({ "ok": false, "error": "not connected" });
            let demo_jid = shared.lock().unwrap().demo_group.clone();
            if client.is_none() && demo_jid.as_deref() == Some(jid_text.as_str()) {
                return json_reply(
                    stream,
                    200,
                    json!({
                        "ok": true,
                        "jid": jid_text,
                        "subject": "设计组",
                        "description": "项目稿、排期与评审都在这里",
                        "participants": [
                            { "jid": "8613912345678@s.whatsapp.net", "phone": "8613912345678@s.whatsapp.net", "role": "SuperAdmin" },
                            { "jid": "8613800138000@s.whatsapp.net", "phone": "8613800138000@s.whatsapp.net", "role": "Member" },
                            { "jid": "8613700001111@s.whatsapp.net", "phone": "8613700001111@s.whatsapp.net", "role": "Member" },
                            { "jid": "8613600002222@s.whatsapp.net", "phone": "8613600002222@s.whatsapp.net", "role": "Member" }
                        ]
                    }),
                );
            }
            if let (Some(client), Some(handle), Ok(jid)) =
                (client, RUNTIME.get(), jid_text.parse::<Jid>())
            {
                match handle.block_on(async move { client.groups().fetch_metadata(&jid).await }) {
                    Ok(metadata) => {
                        let participants: Vec<Value> = metadata
                            .participants
                            .iter()
                            .map(|member| {
                                json!({
                                    "jid": member.jid.to_string(),
                                    "phone": member.phone_number.as_ref().map(|j| j.to_string()),
                                    "username": member.username.as_ref().map(|u| u.to_string()),
                                    "role": format!("{:?}", member.participant_type),
                                })
                            })
                            .collect();
                        body = json!({
                            "ok": true,
                            "jid": metadata.id.to_string(),
                            "subject": metadata.subject,
                            "description": metadata.description,
                            "participants": participants,
                        });
                    }
                    Err(error) => body = json!({ "ok": false, "error": format!("{error:?}") }),
                }
            }
            json_reply(stream, 200, body)
        }
        "/api/react" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let chat = parsed.get("chat").and_then(|v| v.as_str()).unwrap_or("");
                let id = parsed.get("id").and_then(|v| v.as_str()).unwrap_or("");
                let emoji = parsed.get("emoji").and_then(|v| v.as_str()).unwrap_or("");
                let sender = parsed.get("sender").and_then(|v| v.as_str()).unwrap_or("");
                let client = client_slot().lock().unwrap().clone();
                if let (Some(client), Some(handle), Ok(jid)) =
                    (client, RUNTIME.get(), chat.parse::<Jid>())
                {
                    let mut key = wa::MessageKey::default();
                    key.remote_jid = Some(chat.to_string());
                    key.id = Some(id.to_string());
                    key.from_me = Some(false);
                    if !sender.is_empty() {
                        key.participant = Some(sender.to_string());
                    }
                    let emoji = emoji.to_string();
                    handle.spawn(async move {
                        let _ = client.send_reaction_raw(jid, key, &emoji).await;
                    });
                }
                return json_reply(stream, 200, json!({ "ok": true }));
            }
        }
        "/api/quote" => {
            if method == "POST" {
                let body_start = text.find("\r\n\r\n").map(|i| i + 4).unwrap_or(text.len());
                let parsed: Value = serde_json::from_str(&text[body_start..]).unwrap_or(json!({}));
                let chat = parsed.get("chat").and_then(|v| v.as_str()).unwrap_or("");
                let body = parsed.get("text").and_then(|v| v.as_str()).unwrap_or("");
                let quoted_id = parsed.get("quotedId").and_then(|v| v.as_str()).unwrap_or("");
                let quoted_text = parsed.get("quotedText").and_then(|v| v.as_str()).unwrap_or("");
                let quoted_sender = parsed
                    .get("quotedSender")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let client = client_slot().lock().unwrap().clone();
                if let (Some(client), Some(handle), Ok(chat_jid)) =
                    (client, RUNTIME.get(), chat.parse::<Jid>())
                {
                    let sender: Jid = quoted_sender.parse().unwrap_or_else(|_| chat_jid.clone());
                    let quoted_message = wa::Message::text(quoted_text.to_string());
                    let context = whatsapp_rust::wacore::proto_helpers::build_quote_context_with_info(
                        quoted_id,
                        &sender,
                        &chat_jid,
                        &chat_jid,
                        &quoted_message,
                    );
                    let message = wa::Message::text_with_context(body.to_string(), context);
                    handle.spawn(async move {
                        let _ = client.send_message(chat_jid, message).await;
                    });
                }
                return json_reply(stream, 200, json!({ "ok": true }));
            }
        }
        "/api/logs" => {
            json_reply(stream, 200, json!({ "lines": recent_logs(80) }))
        }
        "/api/chats" => {
            let snapshot = shared.lock().unwrap();
            let mut chats: Vec<Value> = Vec::new();
            let mut seen: Vec<String> = Vec::new();

            // History-sync entries first: they carry real contact/group names.
            for chat in &snapshot.chats {
                if seen.contains(&chat.jid) {
                    continue;
                }
                seen.push(chat.jid.clone());
                let last = snapshot.messages.iter().rev().find(|m| m.chat == chat.jid);
                chats.push(json!({
                    "jid": chat.jid,
                    "name": chat.name,
                    "lastAt": last.map(|m| m.ts * 1000).unwrap_or(0),
                    "lastText": last.map(|m| m.text.clone()).unwrap_or_default(),
                    "count": snapshot.messages.iter().filter(|m| m.chat == chat.jid).count(),
                }));
            }

            // Anything that only exists through live messages.
            for message in snapshot.messages.iter().rev() {
                if seen.contains(&message.chat) {
                    continue;
                }
                seen.push(message.chat.clone());
                chats.push(json!({
                    "jid": message.chat,
                    "name": message.name,
                    "lastAt": message.ts * 1000,
                    "lastText": message.text,
                    "count": snapshot.messages.iter().filter(|m| m.chat == message.chat).count(),
                }));
            }
            json_reply(stream, 200, json!({ "chats": chats }))
        }
        "/api/messages" => {
            let chat = query_param(path, "chat").unwrap_or_default();
            let snapshot = shared.lock().unwrap();
            let mut selected: Vec<&crate::Msg> = snapshot
                .messages
                .iter()
                .filter(|m| chat.is_empty() || m.chat == chat)
                .collect();
            selected.sort_by_key(|m| m.ts);
            let list: Vec<Value> = selected
                .iter()
                .map(|m| {
                    json!({
                        "id": m.id,
                        "chat": m.chat,
                        "from": m.from,
                        "fromMe": m.from_me,
                        "ts": m.ts * 1000,
                        "type": "conversation",
                        "text": m.text,
                        "media": m.media,
                        "mediaUrl": m.media.as_ref().map(|_| format!("/api/media/{}", m.id)),
                        "name": m.name,
                        "status": m.status,
                        "reactions": m.reactions,
                    })
                })
                .collect();
            json_reply(stream, 200, json!({ "chat": chat, "messages": list }))
        }
        "/" | "/index.html" => serve_asset(stream, shared, "index.html", "text/html; charset=utf-8", INDEX_HTML),
        "/app.js" => serve_asset(stream, shared, "app.js", "text/javascript; charset=utf-8", APP_JS),
        "/style.css" => serve_asset(stream, shared, "style.css", "text/css; charset=utf-8", STYLE_CSS),
        "/manifest.webmanifest" => http(
            stream,
            200,
            "application/manifest+json; charset=utf-8",
            MANIFEST.as_bytes(),
        ),
        "/icon.svg" => serve_asset(stream, shared, "icon.svg", "image/svg+xml", ICON_SVG),
        _ => json_reply(stream, 404, json!({ "error": "not found" })),
    }
}

/// Plain DNS + TCP probe, so the UI can tell a blocked network apart from a
/// protocol problem. Runs before the protocol handshake.
pub(crate) async fn probe_network(shared: Arc<Mutex<BridgeState>>) {
    use std::time::Duration;

    let target = ("web.whatsapp.com", 443u16);
    let addr = match tokio::time::timeout(Duration::from_secs(6), tokio::net::lookup_host(target)).await {
        Ok(Ok(mut addrs)) => match addrs.next() {
            Some(addr) => addr,
            None => {
                shared.lock().unwrap().net = "dns: no record".to_string();
                return;
            }
        },
        Ok(Err(error)) => {
            shared.lock().unwrap().net = format!("dns: {error}");
            return;
        }
        Err(_) => {
            shared.lock().unwrap().net = "dns: timeout".to_string();
            return;
        }
    };

    match tokio::time::timeout(Duration::from_secs(8), tokio::net::TcpStream::connect(addr)).await {
        Ok(Ok(_)) => shared.lock().unwrap().net = format!("tcp ok {addr}"),
        Ok(Err(error)) => shared.lock().unwrap().net = format!("tcp: {error}"),
        Err(_) => shared.lock().unwrap().net = "tcp: timeout".to_string(),
    }
}

pub(crate) fn serve(port: u16, shared: Arc<Mutex<BridgeState>>) {    let listener = match TcpListener::bind(("127.0.0.1", port)) {
        Ok(listener) => listener,
        Err(error) => {
            shared.lock().unwrap().status = format!("bind failed: {error}");
            return;
        }
    };
    for stream in listener.incoming() {
        if let Ok(mut stream) = stream {
            handle(&mut stream, &shared);
        }
    }
}

#[no_mangle]
#[no_mangle]
pub extern "system" fn Java_com_glass_chat_WaNative_nativeSetKey(
    mut env: JNIEnv,
    _class: JClass,
    hex: JString,
) -> jboolean {
    let text: String = env
        .get_string(&hex)
        .map(|value| value.into())
        .unwrap_or_default();
    let text = text.trim();
    if text.len() != 64 {
        return 0;
    }
    let mut key = Vec::with_capacity(32);
    for index in 0..32 {
        let Ok(byte) = u8::from_str_radix(&text[index * 2..index * 2 + 2], 16) else {
            return 0;
        };
        key.push(byte);
    }
    let _ = STORE_KEY.set(key);
    1
}

#[no_mangle]
pub extern "system" fn Java_com_glass_chat_WaNative_nativeStart(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    port: jint,
) -> jstring {
    let dir: String = env
        .get_string(&data_dir)
        .map(|value| value.into())
        .unwrap_or_default();
    let port = if port > 0 { port as u16 } else { 8788 };

    // Install the ring-buffer logger before touching the local store, otherwise
    // the store startup/load lines are dropped and never show up in /api/logs.
    let _ = log_sink();

    state().lock().unwrap().data_dir = dir.clone();
    if let Some(store) = persist::open(&dir, STORE_KEY.get().cloned()) {
        let (messages, chats) = store.load();
        let shared = state();
        let mut guard = shared.lock().unwrap();
        guard.messages = messages;
        guard.chats = chats;
        guard.store = Some(store);
        let seed = guard.store.clone();
        let seed_messages = guard.messages.clone();
        let seed_chats = guard.chats.clone();
        drop(guard);
        if let Some(seed) = seed {
            // Touch the file on first run so later starts have something to load.
            seed.save(&seed_messages, &seed_chats);
        }
    } else {
        log::warn!("local store unavailable; keeping everything in memory");
    }
    bridge::run(dir, port);

    match env.new_string(format!("started:{port}")) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_glass_chat_WaNative_nativeStatus(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let shared = state();
    let snapshot = shared.lock().unwrap();
    let body = json!({
        "status": snapshot.status,
        "hasQr": snapshot.qr.is_some(),
        "net": snapshot.net,
        "messages": snapshot.messages.len(),
    })
    .to_string();
    match env.new_string(body) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_glass_chat_WaNative_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = format!(
        "glassbridge {} ({} {})",
        env!("CARGO_PKG_VERSION"),
        std::env::consts::OS,
        std::env::consts::ARCH
    );
    match env.new_string(text) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_glass_chat_WaNative_nativeEcho(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let received: String = env
        .get_string(&input)
        .map(|value| value.into())
        .unwrap_or_else(|_| String::from("<decode error>"));
    match env.new_string(format!("echo: {received}")) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
