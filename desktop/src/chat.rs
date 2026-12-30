//! What the two of them wrote, in the same kind of file as on the phone. It stays on this computer.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use serde_json::{json, Value};

#[derive(Clone, Debug, PartialEq)]
pub struct Line {
    pub id: String,
    pub words: String,
    pub ours: bool,
    pub at: i64,
    pub loved: bool,
    /// Spoken. The sound is kept, but only the phones play it so far.
    pub voice: bool,
}

pub struct Chat {
    file: PathBuf,
    lines: Mutex<Vec<Line>>,
    /// What the window shows, until something changes.
    shown: Mutex<Option<Arc<Vec<Line>>>>,
}

fn now() -> i64 {
    let since = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH);
    since.map_or(0, |since| since.as_millis() as i64)
}

fn apply(lines: &mut Vec<Line>, json: &Value) {
    if let Some(id) = json["love"].as_str() {
        if let Some(line) = lines.iter_mut().rev().find(|line| line.id == id) {
            line.loved = json["on"] == true;
        }
    } else if let Some(words) = json["words"].as_str() {
        lines.push(Line {
            id: json["id"].as_str().unwrap_or_default().to_owned(),
            words: words.to_owned(),
            ours: json["ours"] == true,
            at: json["at"].as_i64().unwrap_or(0),
            loved: false,
            voice: json["voice"].is_string(),
        });
    }
}

impl Chat {
    pub fn open(folder: &Path) -> Chat {
        let file = folder.join("chat.jsonl");
        let mut lines = Vec::new();
        for line in std::fs::read_to_string(&file).unwrap_or_default().lines() {
            // One may be cut off, if the power went.
            if let Ok(json) = serde_json::from_str(line) {
                apply(&mut lines, &json);
            }
        }
        Chat { file, lines: Mutex::new(lines), shown: Mutex::default() }
    }

    pub fn add(&self, id: &str, words: &str, ours: bool, voice: Option<&str>) {
        let mut json = json!({ "id": id, "words": words, "ours": ours, "at": now() });
        if let Some(shape) = voice {
            json["voice"] = shape.into();
        }
        self.append(&json);
    }

    /// Gives a message a heart, or takes it back.
    pub fn love(&self, id: &str, on: bool) {
        self.append(&json!({ "love": id, "on": on }));
    }

    fn append(&self, json: &Value) {
        let mut lines = self.lines.lock().unwrap();
        apply(&mut lines, json);
        *self.shown.lock().unwrap() = None;
        // If the disk is full, the message has still been sent or shown.
        if let Ok(mut file) = std::fs::File::options().create(true).append(true).open(&self.file) {
            let _ = file.write_all(format!("{json}\n").as_bytes());
        }
    }

    pub fn latest(&self, most: usize) -> Vec<Line> {
        let lines = self.lines.lock().unwrap();
        lines[lines.len().saturating_sub(most)..].to_vec()
    }

    /// The same without a copy each time. Always ask for as many.
    pub fn shown(&self, most: usize) -> Arc<Vec<Line>> {
        let lines = self.lines.lock().unwrap();
        let mut shown = self.shown.lock().unwrap();
        shown.get_or_insert_with(|| Arc::new(lines[lines.len().saturating_sub(most)..].to_vec())).clone()
    }

    pub fn delete_all(&self) {
        self.lines.lock().unwrap().clear();
        *self.shown.lock().unwrap() = None;
        let _ = std::fs::remove_file(&self.file);
    }
}
