//! Durable local cache: SQLite (the same `libsqlite3-sys` the WhatsApp store
//! links) with per-row AES-256-GCM encryption of message text.
//!
//! `wa_mobile.db` stays owned by the WhatsApp library; this is `glass.db`.

use std::ffi::CString;
use std::os::raw::{c_char, c_int, c_void};
use std::path::PathBuf;
use std::ptr;
use std::sync::{Arc, Mutex};

use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use libsqlite3_sys::{
    sqlite3, sqlite3_bind_blob, sqlite3_bind_int64, sqlite3_bind_text, sqlite3_close,
    sqlite3_column_blob, sqlite3_column_bytes, sqlite3_column_int64, sqlite3_column_text,
    sqlite3_errmsg, sqlite3_exec, sqlite3_finalize, sqlite3_open_v2, sqlite3_prepare_v2,
    sqlite3_step, SQLITE_DONE, SQLITE_OK, SQLITE_OPEN_CREATE, SQLITE_OPEN_READWRITE, SQLITE_ROW,
};

use crate::{ChatEntry, Msg};

const SEALED_PREFIX: &[u8; 5] = b"GLXE1";

pub struct Store {
    conn: Mutex<*mut sqlite3>,
    key: Option<[u8; 32]>,
}

// The connection is only touched while holding the mutex.
unsafe impl Send for Store {}
unsafe impl Sync for Store {}

impl Drop for Store {
    fn drop(&mut self) {
        if let Ok(guard) = self.conn.lock() {
            let db = *guard;
            if !db.is_null() {
                unsafe {
                    sqlite3_close(db);
                }
            }
        }
    }
}

pub fn open(dir: &str, key: Option<Vec<u8>>) -> Option<Arc<Store>> {
    let path = PathBuf::from(format!("{dir}/glass.db"));
    let key = key.and_then(|bytes| <[u8; 32]>::try_from(bytes).ok());
    let c_path = CString::new(path.to_string_lossy().to_string()).ok()?;
    let mut db: *mut sqlite3 = ptr::null_mut();
    let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE;
    let opened = unsafe { sqlite3_open_v2(c_path.as_ptr(), &mut db, flags, ptr::null()) };
    if opened != SQLITE_OK {
        log::warn!("sqlite open failed for {:?}", path);
        return None;
    }
    let store = Store {
        conn: Mutex::new(db),
        key,
    };
    store
        .exec(
            "PRAGMA journal_mode=WAL;
             CREATE TABLE IF NOT EXISTS messages (
               id TEXT PRIMARY KEY, chat TEXT NOT NULL, sender TEXT,
               from_me INTEGER NOT NULL DEFAULT 0, text BLOB, ts INTEGER NOT NULL DEFAULT 0,
               status TEXT, media TEXT, reactions TEXT
             );
             CREATE INDEX IF NOT EXISTS messages_chat ON messages(chat, ts);
             CREATE TABLE IF NOT EXISTS chats (jid TEXT PRIMARY KEY, name TEXT, ts INTEGER NOT NULL DEFAULT 0);",
        )
        .ok()?;
    log::info!(
        "local store ready at {:?} (encrypted={})",
        path,
        key.is_some()
    );
    Some(Arc::new(store))
}

impl Store {
    pub fn encrypted(&self) -> bool {
        self.key.is_some()
    }

    fn exec(&self, sql: &str) -> Result<(), String> {
        let guard = self.conn.lock().unwrap();
        let db = *guard;
        let Ok(c_sql) = CString::new(sql) else {
            return Err("sql contains NUL".to_string());
        };
        let mut err: *mut c_char = ptr::null_mut();
        let code = unsafe { sqlite3_exec(db, c_sql.as_ptr(), None, ptr::null_mut(), &mut err) };
        if code != SQLITE_OK {
            let message = if err.is_null() {
                "sqlite error".to_string()
            } else {
                unsafe { std::ffi::CStr::from_ptr(err).to_string_lossy().to_string() }
            };
            return Err(message);
        }
        Ok(())
    }

    pub fn load(&self) -> (Vec<Msg>, Vec<ChatEntry>) {
        let mut messages = Vec::new();
        let mut chats = Vec::new();
        {
            let guard = self.conn.lock().unwrap();
            let db = *guard;
            if let Some(mut statement) = prepare(
                db,
                "SELECT id, chat, sender, from_me, text, ts, status, media, reactions
                 FROM messages ORDER BY ts ASC",
            ) {
                while unsafe { sqlite3_step(statement) } == SQLITE_ROW {
                    let id = column_text(statement, 0);
                    let chat = column_text(statement, 1);
                    let sender = column_text(statement, 2);
                    let from_me = unsafe { sqlite3_column_int64(statement, 3) } != 0;
                    let sealed = column_blob(statement, 4);
                    let text = self.unseal(&sealed);
                    let ts = unsafe { sqlite3_column_int64(statement, 5) } as u64;
                    let status = column_text(statement, 6);
                    let media = column_text(statement, 7);
                    let reactions = column_text(statement, 8);
                    messages.push(Msg {
                        id,
                        chat,
                        from: sender,
                        from_me,
                        text,
                        ts,
                        name: None,
                        status,
                        reactions: if reactions.is_empty() {
                            Vec::new()
                        } else {
                            reactions.split('\u{1f}').map(|s| s.to_string()).collect()
                        },
                        media: if media.is_empty() { None } else { Some(media) },
                    });
                }
                unsafe { sqlite3_finalize(statement) };
            }
            if let Some(mut statement) = prepare(db, "SELECT jid, name, ts FROM chats ORDER BY ts DESC") {
                while unsafe { sqlite3_step(statement) } == SQLITE_ROW {
                    let name = column_text(statement, 1);
                    chats.push(ChatEntry {
                        jid: column_text(statement, 0),
                        name: if name.is_empty() { None } else { Some(name) },
                        ts: unsafe { sqlite3_column_int64(statement, 2) } as u64,
                    });
                }
                unsafe { sqlite3_finalize(statement) };
            }
        }
        log::info!(
            "loaded {} messages and {} chats from sqlite (encrypted={})",
            messages.len(),
            chats.len(),
            self.encrypted()
        );
        (messages, chats)
    }

    pub fn save(&self, messages: &[Msg], chats: &[ChatEntry]) {
        let guard = self.conn.lock().unwrap();
        let db = *guard;
        if let Err(error) = self.exec_locked(db, "BEGIN IMMEDIATE") {
            log::warn!("sqlite begin failed: {error}");
            return;
        }
        if let Err(error) = self.exec_locked(db, "DELETE FROM messages") {
            log::warn!("sqlite clear failed: {error}");
        }
        let insert = CString::new(
            "INSERT OR REPLACE INTO messages
             (id, chat, sender, from_me, text, ts, status, media, reactions)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
        )
        .unwrap();
        for message in messages {
            let mut statement: *mut libsqlite3_sys::sqlite3_stmt = ptr::null_mut();
            let prepared =
                unsafe { sqlite3_prepare_v2(db, insert.as_ptr(), -1, &mut statement, ptr::null_mut()) };
            if prepared != SQLITE_OK || statement.is_null() {
                continue;
            }
            bind_text(statement, 1, &message.id);
            bind_text(statement, 2, &message.chat);
            bind_text(statement, 3, &message.from);
            unsafe { sqlite3_bind_int64(statement, 4, message.from_me as i64) };
            bind_blob(statement, 5, &self.seal(&message.text));
            unsafe { sqlite3_bind_int64(statement, 6, message.ts as i64) };
            bind_text(statement, 7, &message.status);
            bind_text(statement, 8, message.media.as_deref().unwrap_or(""));
            bind_text(statement, 9, &message.reactions.join("\u{1f}"));
            unsafe {
                sqlite3_step(statement);
                sqlite3_finalize(statement);
            }
        }
        if let Err(error) = self.exec_locked(db, "DELETE FROM chats") {
            log::warn!("sqlite clear chats failed: {error}");
        }
        let chat_insert =
            CString::new("INSERT OR REPLACE INTO chats (jid, name, ts) VALUES (?1, ?2, ?3)").unwrap();
        for chat in chats {
            let mut statement: *mut libsqlite3_sys::sqlite3_stmt = ptr::null_mut();
            let prepared = unsafe {
                sqlite3_prepare_v2(db, chat_insert.as_ptr(), -1, &mut statement, ptr::null_mut())
            };
            if prepared != SQLITE_OK || statement.is_null() {
                continue;
            }
            bind_text(statement, 1, &chat.jid);
            bind_text(statement, 2, chat.name.as_deref().unwrap_or(""));
            unsafe { sqlite3_bind_int64(statement, 3, chat.ts as i64) };
            unsafe {
                sqlite3_step(statement);
                sqlite3_finalize(statement);
            }
        }
        if let Err(error) = self.exec_locked(db, "COMMIT") {
            log::warn!("sqlite commit failed: {error}");
        }
    }

    fn exec_locked(&self, db: *mut sqlite3, sql: &str) -> Result<(), String> {
        let Ok(c_sql) = CString::new(sql) else {
            return Err("sql contains NUL".to_string());
        };
        let code = unsafe { sqlite3_exec(db, c_sql.as_ptr(), None, ptr::null_mut(), ptr::null_mut()) };
        if code == SQLITE_OK {
            Ok(())
        } else {
            let message = unsafe { std::ffi::CStr::from_ptr(sqlite3_errmsg(db)) };
            Err(message.to_string_lossy().to_string())
        }
    }

    fn seal(&self, text: &str) -> Vec<u8> {
        let Some(key) = self.key else {
            return text.as_bytes().to_vec();
        };
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&key));
        let mut nonce_bytes = [0u8; 12];
        rand::fill(&mut nonce_bytes);
        let nonce = Nonce::from_slice(&nonce_bytes);
        let Ok(ciphertext) = cipher.encrypt(nonce, text.as_bytes()) else {
            return text.as_bytes().to_vec();
        };
        let mut out = Vec::with_capacity(SEALED_PREFIX.len() + 12 + ciphertext.len());
        out.extend_from_slice(SEALED_PREFIX);
        out.extend_from_slice(&nonce_bytes);
        out.extend_from_slice(&ciphertext);
        out
    }

    fn unseal(&self, blob: &[u8]) -> String {
        if !blob.starts_with(SEALED_PREFIX) {
            return String::from_utf8_lossy(blob).to_string();
        }
        let Some(key) = self.key else {
            return String::new();
        };
        if blob.len() < SEALED_PREFIX.len() + 12 {
            return String::new();
        }
        let nonce = Nonce::from_slice(&blob[SEALED_PREFIX.len()..SEALED_PREFIX.len() + 12]);
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&key));
        match cipher.decrypt(nonce, &blob[SEALED_PREFIX.len() + 12..]) {
            Ok(plain) => String::from_utf8_lossy(&plain).to_string(),
            Err(_) => String::new(),
        }
    }
}

fn prepare(db: *mut sqlite3, sql: &str) -> Option<*mut libsqlite3_sys::sqlite3_stmt> {
    let c_sql = CString::new(sql).ok()?;
    let mut statement: *mut libsqlite3_sys::sqlite3_stmt = ptr::null_mut();
    let code = unsafe { sqlite3_prepare_v2(db, c_sql.as_ptr(), -1, &mut statement, ptr::null_mut()) };
    if code == SQLITE_OK && !statement.is_null() {
        Some(statement)
    } else {
        None
    }
}

fn column_text(statement: *mut libsqlite3_sys::sqlite3_stmt, index: c_int) -> String {
    unsafe {
        let raw = sqlite3_column_text(statement, index);
        if raw.is_null() {
            return String::new();
        }
        let length = sqlite3_column_bytes(statement, index);
        let slice = std::slice::from_raw_parts(raw, length as usize);
        String::from_utf8_lossy(slice).to_string()
    }
}

fn column_blob(statement: *mut libsqlite3_sys::sqlite3_stmt, index: c_int) -> Vec<u8> {
    unsafe {
        let raw = sqlite3_column_blob(statement, index);
        if raw.is_null() {
            return Vec::new();
        }
        let length = sqlite3_column_bytes(statement, index);
        std::slice::from_raw_parts(raw as *const u8, length as usize).to_vec()
    }
}

fn bind_text(statement: *mut libsqlite3_sys::sqlite3_stmt, index: c_int, value: &str) {
    unsafe {
        sqlite3_bind_text(
            statement,
            index,
            value.as_ptr() as *const c_char,
            value.len() as c_int,
            transient(),
        );
    }
}

fn bind_blob(statement: *mut libsqlite3_sys::sqlite3_stmt, index: c_int, value: &[u8]) {
    unsafe {
        sqlite3_bind_blob(
            statement,
            index,
            value.as_ptr() as *const c_void,
            value.len() as c_int,
            transient(),
        );
    }
}

fn transient() -> Option<unsafe extern "C" fn(*mut c_void)> {
    unsafe { std::mem::transmute::<isize, Option<unsafe extern "C" fn(*mut c_void)>>(-1) }
}
