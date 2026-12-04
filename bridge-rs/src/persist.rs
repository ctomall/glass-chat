//! Durable local cache for messages and chats.
//!
//! `wa_mobile.db` belongs to the WhatsApp library, so the UI cache lives in a
//! plain JSON snapshot next to it. A few thousand messages rewrite in
//! milliseconds and it keeps the bridge free of a second SQLite link.

use std::path::PathBuf;
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::{ChatEntry, Msg};

#[derive(Default, Serialize, Deserialize)]
struct Snapshot {
    messages: Vec<Msg>,
    chats: Vec<ChatEntry>,
}

pub struct Store {
    path: PathBuf,
    write_lock: Mutex<()>,
}

pub fn open(dir: &str) -> Option<Store> {
    let path = PathBuf::from(format!("{dir}/glass-store.json"));
    Some(Store {
        path,
        write_lock: Mutex::new(()),
    })
}

impl Store {
    pub fn load(&self) -> (Vec<Msg>, Vec<ChatEntry>) {
        let text = match std::fs::read_to_string(&self.path) {
            Ok(text) => text,
            Err(_) => {
                log::info!("no local snapshot yet at {:?}", self.path);
                return (Vec::new(), Vec::new());
            }
        };
        match serde_json::from_str::<Snapshot>(&text) {
            Ok(snapshot) => {
                log::info!(
                    "loaded {} messages and {} chats from {:?}",
                    snapshot.messages.len(),
                    snapshot.chats.len(),
                    self.path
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
        match serde_json::to_vec(&snapshot) {
            Ok(bytes) => {
                if let Err(error) = std::fs::write(&self.path, bytes) {
                    log::warn!("could not write local snapshot: {error}");
                }
            }
            Err(error) => log::warn!("could not encode local snapshot: {error}"),
        }
    }
}
