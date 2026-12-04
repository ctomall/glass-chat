//! Native Android companion session (mobile profile).
//!
//! The web-companion profile (`Bot::builder()` + wss://web.whatsapp.com) is what
//! our first bridge used, and it stalled at the handshake. This module follows
//! the profile that actually works on Android: a `MobileCompanionSession` that
//! dials `g.whatsapp.net:443` over TCP and presents Android device props.
//!
//! Shape adapted from hanzalaramz/Wupp's rustbridge (MIT), which uses the same
//! `whatsapp-rust` stack for a linked companion device.

use std::sync::{Arc, Mutex};

use whatsapp_rust::mobile::{
    MobileAppVersion, MobileCertificateExpiryPolicy, MobileDevice, MobileEnvironment,
    MobileLoginOptions, MobileLoginProfile, MobileNoisePrologue, MobilePlatform, MobileSessionError,
    MobileTrust, RegistrationEndpoint, RegistrationIdentity, TcpEndpoint,
};
use whatsapp_rust::store::{Backend, SqliteDatabase, SqliteDatabaseConfig, SqliteStore};
use whatsapp_rust::transport::{RacingTransportFactory, TokioTcpTransportFactory, TransportFactory};
use whatsapp_rust::wacore::companion_reg::CompanionQrPlatform;
use whatsapp_rust::wacore::handshake::WA_CERT_PUB_KEY;
use whatsapp_rust::wacore::libsignal::protocol::KeyPair;
use whatsapp_rust::types::events::{Event, EventKind};
use whatsapp_rust::wacore::types::presence::ReceiptType;
use whatsapp_rust::wacore::proto_helpers::MessageExt;
use whatsapp_rust::wacore::store::traits::DeviceStore;
use whatsapp_rust::wacore::store::{Device as CoreDevice, MobileDeviceKeys};
use whatsapp_rust::wacore::time::{Clock, GlobalClock};
use whatsapp_rust::wacore_binary::token::DICT_VERSION;
use whatsapp_rust::waproto::protobuf::MessageField;
use whatsapp_rust::waproto::whatsapp as wa;
use whatsapp_rust::bot::Bot;
use whatsapp_rust::download::DownloadLimits;
use whatsapp_rust::{
    ClockedRuntime, MobileCompanionSession, MobileEphemeralKeyProvider, Runtime, TokioRuntime,
};

use crate::{log_sink, probe_network, state, BridgeState};

const MOBILE_ENVIRONMENT_ID: &str = "glass-chat-android-companion";
const REGISTRATION_ENDPOINT: &str = "https://v.whatsapp.net/v2";
const TCP_HOST: &str = "g.whatsapp.net";
const TCP_PORT: u16 = 443;
const TCP_PORT_FALLBACK: u16 = 5222;
const APP_VERSION: &str = "2.26.47.78";

/// WhatsApp's native mobile registration public key (companion login makes no
/// registration HTTP call, but the environment anchors the trust roots).
const WA_MOBILE_REGISTRATION_PUB_KEY: [u8; 32] = [
    0x8e, 0x8c, 0x0f, 0x74, 0xc3, 0xeb, 0xc5, 0xd7, 0xa6, 0x86, 0x5c, 0x6c, 0x3c, 0x84, 0x38, 0x56,
    0xb0, 0x61, 0x21, 0xcc, 0xe8, 0xea, 0x77, 0x4d, 0x22, 0xfb, 0x6f, 0x12, 0x25, 0x12, 0x30, 0x2d,
];

struct OsRngEphemeralKeyProvider;

impl MobileEphemeralKeyProvider for OsRngEphemeralKeyProvider {
    fn generate(&self) -> Result<KeyPair, MobileSessionError> {
        Ok(KeyPair::generate(&mut rand::rng()))
    }
}

fn environment() -> Result<MobileEnvironment, String> {
    let registration =
        RegistrationEndpoint::new(REGISTRATION_ENDPOINT).map_err(|e| format!("registration: {e}"))?;
    let connection = TcpEndpoint::new(TCP_HOST, TCP_PORT).map_err(|e| format!("endpoint: {e}"))?;
    let trust = MobileTrust::new(WA_MOBILE_REGISTRATION_PUB_KEY, WA_CERT_PUB_KEY)
        .map_err(|e| format!("trust: {e}"))?;
    MobileEnvironment::new(MOBILE_ENVIRONMENT_ID, registration, connection, trust)
        .map_err(|e| format!("environment: {e}"))
}

fn fresh_keys(clock: &dyn Clock) -> MobileDeviceKeys {
    let generated = CoreDevice::new_with_clock(clock);
    MobileDeviceKeys {
        registration_id: generated.registration_id,
        noise_key: generated.noise_key,
        identity_key: generated.identity_key,
        signed_pre_key: generated.signed_pre_key,
        signed_pre_key_id: generated.signed_pre_key_id,
        signed_pre_key_signature: generated.signed_pre_key_signature,
        adv_secret_key: generated.adv_secret_key,
    }
}

/// Stable pseudo device id: generated once and kept next to the session.
fn phone_id(dir: &str) -> String {
    let path = std::path::Path::new(dir).join("phone_id");
    if let Ok(existing) = std::fs::read_to_string(&path) {
        let trimmed = existing.trim();
        if trimmed.len() >= 16 {
            return trimmed.to_string();
        }
    }
    let nanos = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let id = format!("{:032x}", nanos ^ (std::process::id() as u128));
    let _ = std::fs::write(&path, &id);
    id
}

fn transport(runtime: Arc<dyn Runtime>) -> Result<Arc<dyn TransportFactory>, String> {
    let primary = TokioTcpTransportFactory::new(TCP_HOST, TCP_PORT)
        .map_err(|e| format!("primary transport: {e}"))?;
    let fallback = TokioTcpTransportFactory::new(TCP_HOST, TCP_PORT_FALLBACK)
        .map_err(|e| format!("fallback transport: {e}"))?;
    Ok(Arc::new(RacingTransportFactory::new(
        Arc::new(primary),
        Arc::new(fallback),
        runtime,
    )))
}

async fn prepare_session(
    backend: &Arc<SqliteStore>,
    clock: &Arc<dyn Clock>,
    dir: &str,
) -> Result<Arc<MobileCompanionSession>, String> {
    let app_version = MobileAppVersion::parse(APP_VERSION).map_err(|e| format!("app version: {e}"))?;

    let device = MobileDevice::builder()
        .manufacturer("Google".to_string())
        .device("Pixel 8".to_string())
        .os_version("14".to_string())
        .os_build_number("UP1A.231005.007".to_string())
        .phone_id(phone_id(dir))
        .locale_language("en".to_string())
        .locale_country("US".to_string())
        .mcc("000".to_string())
        .mnc("000".to_string())
        .build();

    let profile = MobileLoginProfile::new(MobilePlatform::Android, app_version, device)
        .map_err(|e| format!("profile: {e}"))?;

    let mut props_version = wa::device_props::AppVersion::default();
    props_version.primary = Some(2);
    props_version.secondary = Some(26);
    props_version.tertiary = Some(47);
    props_version.quaternary = Some(78);

    let mut device_props = wa::DeviceProps::default();
    device_props.os = Some("14".to_string());
    device_props.version = MessageField::some(props_version);
    device_props.platform_type = Some(wa::device_props::PlatformType::ANDROID_PHONE);

    let existing = backend
        .load()
        .await
        .map_err(|e| format!("load device: {e}"))?;

    let (identity, pending_keys) = match existing.as_ref() {
        Some(device) => (
            RegistrationIdentity::from_public_keys(
                device.identity_key.public_key.public_key_bytes(),
                device.noise_key.public_key.public_key_bytes(),
            ),
            None,
        ),
        None => {
            let keys = fresh_keys(&**clock);
            let identity = RegistrationIdentity::from_public_keys(
                keys.identity_key.public_key.public_key_bytes(),
                keys.noise_key.public_key.public_key_bytes(),
            );
            (identity, Some(keys))
        }
    };

    let built = MobileCompanionSession::builder()
        .environment(environment()?)
        .profile(profile)
        .options(MobileLoginOptions::default())
        .identity(identity)
        .device_props(device_props)
        .qr_platform(CompanionQrPlatform::ANDROID_PHONE)
        .prologue(MobileNoisePrologue::new(DICT_VERSION))
        .ephemeral_keys(Arc::new(OsRngEphemeralKeyProvider))
        .build()
        .map_err(|e| format!("session build: {e}"))?;

    let session = Arc::new(
        built
            .with_certificate_expiry_policy(MobileCertificateExpiryPolicy::IfPresent)
            .with_pairing_display("Android".to_string())
            .map_err(|e| format!("pairing display: {e}"))?,
    );

    if let Some(keys) = pending_keys {
        let backend_dyn: Arc<dyn Backend> = Arc::clone(backend) as Arc<dyn Backend>;
        session
            .provision(backend_dyn, keys)
            .await
            .map_err(|e| format!("provision: {e}"))?;
    }

    Ok(session)
}

fn spawn_http(port: u16, shared: Arc<Mutex<BridgeState>>) {
    std::thread::spawn(move || super::serve(port, shared));
}

pub fn run(dir: String, port: u16) {
    let _ = log_sink();
    log::info!("mobile companion start dir={dir} port={port}");
    let shared = state();

    spawn_http(port, shared.clone());

    let runtime = match tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
    {
        Ok(runtime) => runtime,
        Err(error) => {
            shared.lock().unwrap().status = format!("runtime failed: {error}");
            return;
        }
    };
    let _ = crate::RUNTIME.set(runtime.handle().clone());

    runtime.block_on(async move {
        tokio::spawn(probe_network(shared.clone()));

        let dir_for_marker = dir.clone();
        let marker_connected = dir_for_marker.clone();
        let marker_logout = dir_for_marker.clone();
        let clock: Arc<dyn Clock> = Arc::new(GlobalClock);
        let db_url = format!("{dir}/wa_mobile.db");
        // A store only counts as a real login when the `linked` marker exists;
        // the marker is written on the first successful connection. Without it
        // the database is a half-paired leftover that would make the client
        // spin forever in "reconnecting" instead of showing a fresh QR.
        let linked_marker = format!("{dir}/linked");
        let has_db = std::path::Path::new(&db_url).exists();
        let linked = std::path::Path::new(&linked_marker).exists();
        if has_db && !linked {
            log::warn!("discarding unpaired session store (no linked marker)");
            let _ = std::fs::remove_file(&db_url);
            let _ = std::fs::remove_file(format!("{db_url}-wal"));
            let _ = std::fs::remove_file(format!("{db_url}-shm"));
        }
        let existing_store = std::fs::metadata(&db_url).map(|m| m.len()).unwrap_or(0);
        log::info!("session store: {existing_store} bytes at {db_url} (linked={linked})");
        let db = match SqliteDatabase::open(
            &db_url,
            SqliteDatabaseConfig::default().with_read_pool_size(1),
        )
        .await
        {
            Ok(db) => db,
            Err(error) => {
                log::error!("sqlite open failed: {error}");
                shared.lock().unwrap().status = format!("store failed: {error}");
                return;
            }
        };
        let backend = Arc::new(db.store(1).with_clock(Arc::clone(&clock)));

        let session = match prepare_session(&backend, &clock, &dir).await {
            Ok(session) => session,
            Err(error) => {
                log::error!("companion session failed: {error}");
                shared.lock().unwrap().status = format!("session failed: {error}");
                return;
            }
        };
        log::info!("companion session ready");

        let runtime_arc: Arc<dyn Runtime> = Arc::new(ClockedRuntime::new(
            Arc::new(TokioRuntime),
            Arc::clone(&clock),
        ));
        let transport = match transport(Arc::clone(&runtime_arc)) {
            Ok(factory) => factory,
            Err(error) => {
                log::error!("transport failed: {error}");
                shared.lock().unwrap().status = format!("transport failed: {error}");
                return;
            }
        };

        let backend_dyn: Arc<dyn Backend> = Arc::clone(&backend) as Arc<dyn Backend>;
        let qr_state = shared.clone();
        let connected_state = shared.clone();
        let message_state = shared.clone();

        let bot = Bot::builder()
            .with_backend_arc(backend_dyn)
            .with_runtime_arc(runtime_arc)
            .with_mobile_companion_session(session, transport)
            .on_qr_code(move |code, _timeout| {
                let qr_state = qr_state.clone();
                async move {
                    log::info!("qr received ({} chars)", code.len());
                    let mut guard = qr_state.lock().unwrap();
                    guard.qr = Some(code);
                    guard.status = "qr".to_string();
                }
            })
            .on_connected(move |client| {
                let connected_state = connected_state.clone();
                let marker_path = format!("{marker_connected}/linked");
                async move {
                    log::info!("connection open");
                    let _ = std::fs::write(&marker_path, b"1");
                    let ghost = connected_state.lock().unwrap().settings.ghost;
                    if ghost {
                        let _ = client.presence().set_unavailable().await;
                    }
                    *crate::client_slot().lock().unwrap() = Some(client);
                    let mut guard = connected_state.lock().unwrap();
                    guard.status = "open".to_string();
                    guard.qr = None;
                }
            })
            .on_message(move |ctx| {
                let message_state = message_state.clone();
                async move {
                    // Reactions arrive as regular messages carrying a reaction body.
                    if let Some(reaction) = ctx.message.reaction_message.as_option() {
                        let target_id = reaction
                            .key
                            .as_option()
                            .and_then(|key| key.id.clone())
                            .unwrap_or_default();
                        let emoji = reaction.text.clone().unwrap_or_default();
                        if !target_id.is_empty() {
                            let mut guard = message_state.lock().unwrap();
                            if let Some(message) =
                                guard.messages.iter_mut().find(|m| m.id == target_id)
                            {
                                if emoji.is_empty() {
                                    message.reactions.clear();
                                } else if !message.reactions.contains(&emoji) {
                                    message.reactions.push(emoji);
                                }
                            }
                        }
                        return;
                    }

                    let mut text = ctx.message.text_content().unwrap_or_default().to_string();
                    let mut inbound_media: Option<String> = None;
                    if let Some(audio) = ctx.message.audio_message.as_option() {
                        inbound_media = audio.mimetype.clone();
                        if text.is_empty() {
                            text = if audio.ptt.unwrap_or(false) {
                                "[语音]".to_string()
                            } else {
                                "[音频]".to_string()
                            };
                        }
                    }
                    if let Some(video) = ctx.message.video_message.as_option() {
                        inbound_media = video.mimetype.clone();
                        if text.is_empty() {
                            text = "[视频]".to_string();
                        }
                    }
                    if let Some(document) = ctx.message.document_message.as_option() {
                        inbound_media = document.mimetype.clone();
                        if text.is_empty() {
                            text = document
                                .file_name
                                .clone()
                                .unwrap_or_else(|| "文件".to_string());
                        }
                    }
                    if text.is_empty() {
                        return;
                    }
                    let chat = ctx.info.source.chat.to_string();
                    let from_me = ctx.info.source.is_from_me;
                    let message_id = ctx.info.id.to_string();
                    let raw_name = ctx.info.push_name.to_string();
                    let name = if raw_name.is_empty() { None } else { Some(raw_name) };

                    // Scope the mutex guard in its own block: a guard held across
                    // an await would make the handler future non-Send.
                    let saved = crate::Msg {
                            id: message_id.clone(),
                            chat: chat.clone(),
                            from: ctx.info.source.sender.to_string(),
                            from_me,
                            status: if from_me { "pending".to_string() } else { String::new() },
                        reactions: Vec::new(),
                        media: inbound_media.clone(),
                            text: text.to_string(),
                            ts: std::time::SystemTime::now()
                                .duration_since(std::time::UNIX_EPOCH)
                                .map(|d| d.as_secs())
                                .unwrap_or(0),
                            name,
                    };
                    let (hide_ticks, store) = {
                        let mut guard = message_state.lock().unwrap();
                        if guard.messages.iter().any(|m| m.id == saved.id) {
                            return;
                        }
                        guard.messages.push(saved.clone());
                        if guard.messages.len() > 500 {
                            guard.messages.remove(0);
                        }
                        guard.chats.push(crate::ChatEntry {
                            jid: saved.chat.clone(),
                            name: saved.name.clone(),
                            ts: saved.ts,
                        });
                        (guard.settings.hide_ticks, guard.store.clone())
                    };
                    if let Some(store) = store {
                        let (messages, chats) = {
                            let guard = message_state.lock().unwrap();
                            (guard.messages.clone(), guard.chats.clone())
                        };
                        store.save(&messages, &chats);
                    }

                    // Inbound media: download + decrypt into memory, then expose
                    // it through /api/media/<id> for the WebView.
                    let image = ctx.message.image_message.as_option().cloned();
                    if let Some(image) = image {
                        let mimetype = image.mimetype.clone().unwrap_or_else(|| "image/jpeg".into());
                        let client = crate::client_slot().lock().unwrap().clone();
                        if let Some(client) = client {
                            match client.download(&image, DownloadLimits::default()).await {
                                Ok(bytes) => {
                                    let mut guard = message_state.lock().unwrap();
                                    guard.media.insert(message_id.clone(), (bytes, mimetype.clone()));
                                    if let Some(message) = guard.messages.iter_mut().find(|m| m.id == message_id) {
                                        message.media = Some(mimetype);
                                    }
                                    log::info!("media stored for {message_id}");
                                }
                                Err(error) => log::warn!("media download failed: {error}"),
                            }
                        }
                    }

                    // Read receipts (and therefore the other side's blue ticks)
                    // are user-visible: honour the privacy switch.
                    if !from_me && !hide_ticks {
                        let client = crate::client_slot().lock().unwrap().clone();
                        if let Some(client) = client {
                            let chat_jid = ctx.info.source.chat.clone();
                            let sender_jid = ctx.info.source.sender.clone();
                            let _ = client
                                .mark_as_read(&chat_jid, Some(&sender_jid), &[message_id.as_str()])
                                .await;
                        }
                    }
                }
            })
            .on_event_for(&[EventKind::HistorySync], {
                let history_state = shared.clone();
                move |event, _client| {
                    let history_state = history_state.clone();
                    async move {
                        let Event::HistorySync(lazy) = &*event else { return };
                        let Some(history) = lazy.get() else { return };
                        let mut guard = history_state.lock().unwrap();
                        let mut added = 0usize;
                        for convo in &history.conversations {
                            let jid = convo.id.clone();
                            if jid.is_empty() { continue; }
                            let name = convo
                                .name
                                .clone()
                                .filter(|s| !s.is_empty())
                                .or_else(|| convo.display_name.clone().filter(|s| !s.is_empty()));
                            if let Some(existing) = guard.chats.iter_mut().find(|c| c.jid == jid) {
                                if existing.name.is_none() { existing.name = name; }
                            } else {
                                guard.chats.push(crate::ChatEntry { jid, name, ts: 0 });
                                added += 1;
                            }
                        }
                        let mut added_msgs = 0usize;
                        for convo in &history.conversations {
                            let jid = convo.id.clone();
                            if jid.is_empty() {
                                continue;
                            }
                            for hist in &convo.messages {
                                let Some(wmi) = hist.message.as_option() else { continue };
                                let Some(key) = wmi.key.as_option() else { continue };
                                let Some(content) = wmi.message.as_option() else { continue };
                                let text = content.text_content().unwrap_or_default();
                                if text.is_empty() {
                                    continue;
                                }
                                let id = key
                                    .id
                                    .clone()
                                    .unwrap_or_else(|| format!("h-{jid}-{added_msgs}"));
                                if guard.messages.iter().any(|m| m.id == id) {
                                    continue;
                                }
                                let from_me = key.from_me.unwrap_or(false);
                                guard.messages.push(crate::Msg {
                                    id,
                                    chat: jid.clone(),
                                    from: key
                                        .participant
                                        .clone()
                                        .unwrap_or_else(|| jid.clone()),
                                    from_me,
                                    status: if from_me { "pending".to_string() } else { String::new() },
                                    reactions: Vec::new(),
                                    media: None,
                                    text: text.to_string(),
                                    ts: wmi.message_timestamp.unwrap_or(0) as u64,
                                    name: None,
                                });
                                added_msgs += 1;
                            }
                        }
                        if guard.messages.len() > 2000 {
                            let overflow = guard.messages.len() - 2000;
                            guard.messages.drain(0..overflow);
                        }
                        log::info!(
                            "history sync: +{added} chats, +{added_msgs} messages (total {}/{})",
                            guard.chats.len(),
                            guard.messages.len()
                        );
                        let store = guard.store.clone();
                        let messages = guard.messages.clone();
                        let chats = guard.chats.clone();
                        drop(guard);
                        if let Some(store) = store {
                            store.save(&messages, &chats);
                        }
                    }
                }
            })
            .on_event_for(&[EventKind::Receipt], {
                let receipt_state = shared.clone();
                move |event, _client| {
                    let receipt_state = receipt_state.clone();
                    async move {
                        let Event::Receipt(receipt) = &*event else { return };
                        let status = match receipt.r#type {
                            ReceiptType::Read | ReceiptType::ReadSelf => "read",
                            ReceiptType::Played | ReceiptType::PlayedSelf => "played",
                            ReceiptType::Delivered => "delivered",
                            _ => return,
                        };
                        let mut guard = receipt_state.lock().unwrap();
                        let mut touched = 0usize;
                        for id in &receipt.message_ids {
                            let id = id.to_string();
                            for message in guard.messages.iter_mut().filter(|m| m.id == id) {
                                message.status = status.to_string();
                                touched += 1;
                            }
                        }
                        if touched > 0 {
                            log::info!("receipt {status} for {touched} message(s)");
                            let store = guard.store.clone();
                            let messages = guard.messages.clone();
                            let chats = guard.chats.clone();
                            drop(guard);
                            if let Some(store) = store {
                                store.save(&messages, &chats);
                            }
                        }
                    }
                }
            })
            .on_logged_out(move |_info| {
                let marker_path = format!("{marker_logout}/linked");
                async move {
                    log::warn!("logged out");
                    let _ = std::fs::remove_file(&marker_path);
                }
            })
            .build()
            .await;

        match bot {
            Ok(bot) => {
                let _ = bot.run().await;
            }
            Err(error) => {
                log::error!("bot build failed: {error}");
                shared.lock().unwrap().status = format!("build failed: {error}");
            }
        }
    });
}
