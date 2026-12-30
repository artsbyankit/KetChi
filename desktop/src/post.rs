//! Brings every letter to the partner once and in order, with or without a movie. Each stays in a file here until the
//! partner's KetChi confirms it. The same as Post.kt on the phone, and it has to stay that way.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

use ketchi_client::{receive_mail, send_mail, MailError};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::chat::Chat;
use crate::store;

const MOST_KNOWN: usize = 300;
const AGAIN: Duration = Duration::from_secs(6);
const GREET_AGAIN: Duration = Duration::from_secs(5);
const SOON: Duration = Duration::from_secs(3);

/// Something for the partner. `about` is another message, for example the one that gets a heart.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Letter {
    pub id: String,
    pub kind: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub about: String,
}

/// Where letters go right now.
#[derive(Clone, PartialEq)]
pub struct Place {
    pub address: String,
    pub room: String,
    pub client_id: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Kept {
    waiting: Vec<Letter>,
    /// What has arrived, as the partner sends a letter again when our receipt got lost.
    known: Vec<String>,
    /// Their KetChi knows letters. Before 0.1.5 it didn't.
    partner_knows: bool,
}

#[derive(Default)]
struct Inside {
    kept: Kept,
    receipts: Vec<String>,
    sent_at: Option<Instant>,
    greeted_at: Option<Instant>,
    /// `None` while the partner can't be reached.
    place: Option<Place>,
    news: Vec<Letter>,
}

pub struct Post {
    file: PathBuf,
    inside: Mutex<Inside>,
    changed: Condvar,
    stopped: AtomicBool,
    pub chat: Chat,
    voices: PathBuf,
}

impl Post {
    pub fn start(folder: &Path) -> Arc<Post> {
        let file = folder.join("post.json");
        let kept = std::fs::read(&file).ok().and_then(|json| serde_json::from_slice(&json).ok()).unwrap_or_default();
        let post = Arc::new(Post {
            file,
            inside: Mutex::new(Inside { kept, ..Default::default() }),
            changed: Condvar::new(),
            stopped: AtomicBool::new(false),
            chat: Chat::open(folder),
            voices: folder.join("voice"),
        });
        let (out, incoming) = (post.clone(), post.clone());
        std::thread::spawn(move || {
            while !out.is_stopped() {
                out.send_next();
            }
        });
        std::thread::spawn(move || incoming.receive());
        post
    }

    pub fn stop(&self) {
        self.stopped.store(true, Ordering::Relaxed);
        self.changed.notify_all();
    }

    fn is_stopped(&self) -> bool {
        self.stopped.load(Ordering::Relaxed)
    }

    /// Without room on the disk it all still works, until KetChi is closed.
    fn keep(&self, kept: &Kept) {
        if let Ok(json) = serde_json::to_vec(kept) {
            let _ = store::write(&self.file, &json);
        }
    }

    pub fn set_place(&self, place: Option<Place>) {
        let mut inside = self.inside.lock().unwrap();
        if inside.place != place {
            inside.place = place;
            self.changed.notify_all();
        }
    }

    pub fn say(&self, words: &str) {
        let words = words.trim();
        if !words.is_empty() {
            let id = self.send("say", words, "");
            self.chat.add(&id, words, true, None);
        }
    }

    pub fn love(&self, id: &str, on: bool) {
        self.chat.love(id, on);
        self.send("love", if on { "on" } else { "off" }, id);
    }

    /// Returns its id.
    pub fn send(&self, kind: &str, text: &str, about: &str) -> String {
        let id = uuid::Uuid::new_v4().to_string()[..8].to_owned();
        let letter = Letter { id: id.clone(), kind: kind.into(), text: text.into(), about: about.into() };
        let mut inside = self.inside.lock().unwrap();
        inside.kept.waiting.push(letter);
        self.keep(&inside.kept);
        self.changed.notify_all();
        id
    }

    /// Something hasn't reached the partner, and won't in the next moment.
    pub fn is_waiting(&self) -> bool {
        let inside = self.inside.lock().unwrap();
        let late = inside.sent_at.is_some_and(|at| at.elapsed() > SOON);
        !inside.kept.waiting.is_empty() && (inside.place.is_none() || late)
    }

    /// Everything new since the last time.
    pub fn take_news(&self) -> Vec<Letter> {
        std::mem::take(&mut self.inside.lock().unwrap().news)
    }

    /// For a new partner: these were meant for someone else.
    pub fn forget(&self) {
        let mut inside = self.inside.lock().unwrap();
        inside.kept.waiting.clear();
        inside.kept.partner_knows = false;
        inside.receipts.clear();
        inside.sent_at = None;
        self.keep(&inside.kept);
    }

    /// What an older KetChi can still get, while both are in a movie.
    pub fn take_for_old_partner(&self) -> Option<String> {
        let mut inside = self.inside.lock().unwrap();
        if inside.kept.partner_knows || inside.kept.waiting.is_empty() {
            return None;
        }
        let letter = inside.kept.waiting.remove(0);
        self.keep(&inside.kept);
        (letter.kind == "say").then_some(letter.text)
    }

    fn send_next(&self) {
        let (place, text) = {
            let mut inside = self.inside.lock().unwrap();
            let next = inside.place.clone().and_then(|place| Some((place, next_to_send(&mut inside)?)));
            let Some(next) = next else {
                let _unused = self.changed.wait_timeout(inside, Duration::from_millis(400)).unwrap();
                return;
            };
            next
        };
        match send_mail(&place.address, &place.room, &place.client_id, &text) {
            Ok(()) => {}
            Err(MailError::Unknown) => std::thread::sleep(Duration::from_secs(5)),
            Err(MailError::Offline) => std::thread::sleep(Duration::from_secs(1)),
        }
    }

    fn receive(&self) {
        let (mut after, mut room) = (0, String::new());
        while !self.is_stopped() {
            let place = self.inside.lock().unwrap().place.clone();
            let Some(place) = place else {
                std::thread::sleep(Duration::from_millis(400));
                continue;
            };
            if place.room != room {
                after = 0;
                room = place.room.clone();
            }
            match receive_mail(&place.address, &place.room, &place.client_id, after) {
                Ok(letters) => {
                    for mail in letters {
                        after = after.max(mail.id);
                        // One that can't be read may come from a newer KetChi.
                        if let Ok(json) = serde_json::from_str(&mail.text) {
                            self.open(json);
                        }
                    }
                }
                Err(MailError::Unknown) => std::thread::sleep(Duration::from_secs(5)),
                Err(MailError::Offline) => std::thread::sleep(Duration::from_secs(1)),
            }
        }
    }

    fn open(&self, json: Value) {
        let mut inside = self.inside.lock().unwrap();
        if !inside.kept.partner_knows {
            inside.kept.partner_knows = true;
            self.keep(&inside.kept);
        }
        self.changed.notify_all();
        if json.get("hello").is_some() {
            inside.receipts.push("hello".into());
            return;
        }
        if let Some(id) = json["got"].as_str() {
            if inside.kept.waiting.first().is_some_and(|letter| letter.id == id) {
                inside.kept.waiting.remove(0);
                inside.sent_at = None;
                self.keep(&inside.kept);
            }
            return;
        }
        let Ok(letter) = serde_json::from_value::<Letter>(json) else { return };
        inside.receipts.push(letter.id.clone());
        if inside.kept.known.contains(&letter.id) {
            return;
        }
        inside.kept.known.push(letter.id.clone());
        if inside.kept.known.len() > MOST_KNOWN {
            inside.kept.known.remove(0);
        }
        self.keep(&inside.kept);
        match letter.kind.as_str() {
            "say" => self.chat.add(&letter.id, &letter.text, false, None),
            "love" => self.chat.love(&letter.about, letter.text == "on"),
            "voice" => {
                // Kept as it came, so that a later KetChi can play it. The partner chose the id, so it is checked.
                if letter.id.bytes().all(|b| b.is_ascii_alphanumeric()) && std::fs::create_dir_all(&self.voices).is_ok() {
                    let _ = std::fs::write(self.voices.join(format!("{}.base64", letter.id)), &letter.text);
                }
                self.chat.add(&letter.id, "", false, Some(&letter.about));
            }
            _ => {}
        }
        inside.news.push(letter);
    }

    pub fn delete_messages(&self) {
        self.chat.delete_all();
        if self.voices.exists() {
            let _ = std::fs::remove_dir_all(&self.voices);
        }
    }
}

/// Receipts first, then the oldest letter. One at a time, so they arrive in order.
fn next_to_send(inside: &mut Inside) -> Option<String> {
    if !inside.receipts.is_empty() {
        return Some(json!({ "got": inside.receipts.remove(0) }).to_string());
    }
    if !inside.kept.partner_knows && inside.greeted_at.is_none_or(|at| at.elapsed() > GREET_AGAIN) {
        inside.greeted_at = Some(Instant::now());
        return Some(json!({ "hello": 1 }).to_string());
    }
    let letter = inside.kept.waiting.first()?;
    if !inside.kept.partner_knows || inside.sent_at.is_some_and(|at| at.elapsed() < AGAIN) {
        return None;
    }
    let text = serde_json::to_string(letter).ok()?;
    inside.sent_at = Some(Instant::now());
    Some(text)
}
