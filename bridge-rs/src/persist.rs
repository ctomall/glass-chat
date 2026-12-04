//! Durable local cache for messages and chats.
//!
//! `wa_mobile.db` belongs to the WhatsApp library, so the UI cache lives in a
//! snapshot next to it. When the shell supplies a Keystore-backed key the file
//! is AES-256-GCM encrypted: `GLXE1 | nonce(12) | ciphertext`.

use std::path::PathBuf;
use std::sync::Mutex;

use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use serde::{Deserialize, Serialize};

use crate::{ChatEntry, Msg};

const MAGIC: &[u8; 5] = b"GLXE1";

#[derive(Default, Serialize, Deserialize)]
struct Snapshot {
    messages: Vec<Msg>,
    chats: Vec<ChatEntry>,
}

pub struct Store {
    path: PathBuf,
    key: Option<[u8; 32]>,
    write_lock: Mutex<()>,
}

pub fn open(dir: &str, key: Option<Vec<u8>>) -> Option<Store> {
    let path = PathBuf::from(format!("{dir}/glass-store.json"));
    let key = key.and_then(|bytes| <[u8; 32]>::try_from(bytes).ok());
    Some(Store {
        path,
        key,
        write_lock: Mutex::new(()),
    })
}

impl Store {
    pub fn encrypted(&self) -> bool {
        self.key.is_some()
    }

    pub fn load(&self) -> (Vec<Msg>, Vec<ChatEntry>) {
        let bytes = match std::fs::read(&self.path) {
            Ok(bytes) => bytes,
            Err(_) => {
                log::info!("no local snapshot yet at {:?}", self.path);
                return (Vec::new(), Vec::new());
            }
        };

        let file_encrypted = bytes.starts_with(MAGIC);
        let plaintext = if file_encrypted {
            match self.decrypt(&bytes) {
                Some(text) => text,
                None => {
                    log::warn!("snapshot decryption failed; starting empty");
                    return (Vec::new(), Vec::new());
                }
            }
        } else {
            bytes
        };

        match serde_json::from_slice::<Snapshot>(&plaintext) {
            Ok(snapshot) => {
                log::info!(
                    "loaded {} messages and {} chats from {:?} (fileEncrypted={}, keyLoaded={})",
                    snapshot.messages.len(),
                    snapshot.chats.len(),
                    self.path,
                    file_encrypted,
                    self.encrypted()
                );
                (snapshot.messages, snapshot.chats)
            }
            Err(error) => {
                log::warn!("local snapshot unreadable ({error}); starting empty");
                (Vec::new(), Vec::new())
            }
        }
    }

    pub fn save(&self, messages: &[Msg], chats: &[ChatEntry]) {
        let _guard = self.write_lock.lock().unwrap();
        let snapshot = Snapshot {
            messages: messages.to_vec(),
            chats: chats.to_vec(),
        };
        let Ok(json) = serde_json::to_vec(&snapshot) else {
            log::warn!("could not encode local snapshot");
            return;
        };
        let payload = match self.encrypt(&json) {
            Some(cipher) => cipher,
            None => json,
        };
        if let Err(error) = std::fs::write(&self.path, payload) {
            log::warn!("could not write local snapshot: {error}");
        }
    }

    fn encrypt(&self, plaintext: &[u8]) -> Option<Vec<u8>> {
        let key = self.key?;
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&key));
        let mut nonce_bytes = [0u8; 12];
        rand::fill(&mut nonce_bytes);
        let nonce = Nonce::from_slice(&nonce_bytes);
        let ciphertext = cipher.encrypt(nonce, plaintext).ok()?;
        let mut out = Vec::with_capacity(MAGIC.len() + 12 + ciphertext.len());
        out.extend_from_slice(MAGIC);
        out.extend_from_slice(&nonce_bytes);
        out.extend_from_slice(&ciphertext);
        Some(out)
    }

    fn decrypt(&self, blob: &[u8]) -> Option<Vec<u8>> {
        let key = self.key?;
        if blob.len() < MAGIC.len() + 12 {
            return None;
        }
        let nonce = Nonce::from_slice(&blob[MAGIC.len()..MAGIC.len() + 12]);
        let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(&key));
        cipher.decrypt(nonce, &blob[MAGIC.len() + 12..]).ok()
    }
}
