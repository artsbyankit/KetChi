//! The small things around a movie: what to watch next, secret notes, movies to go on with, and asking who still watches.
//! Each follows the rules of the phone's file with the same name.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::json;

use crate::chat::Chat;
use crate::post::{Letter, Post};
use crate::store;

fn read<T: DeserializeOwned + Default>(file: &Path) -> T {
    std::fs::read(file).ok().and_then(|json| serde_json::from_slice(&json).ok()).unwrap_or_default()
}

/// Without room on the disk it all works until KetChi is closed.
fn keep(file: &Path, what: &impl Serialize) {
    if let Ok(json) = serde_json::to_vec(what) {
        let _ = store::write(file, &json);
    }
}

// ---- What to watch next ----

/// A movie the two of them want to watch. `id` is the same on both sides.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct NextMovie {
    pub id: String,
    pub title: String,
    pub ours: bool,
}

pub struct NextList {
    file: PathBuf,
    pub movies: Vec<NextMovie>,
}

const MOST_NEXT: usize = 200;

impl NextList {
    pub fn open(folder: &Path) -> NextList {
        let file = folder.join("next.json");
        NextList { movies: read(&file), file }
    }

    pub fn add(&mut self, id: &str, title: &str, ours: bool) {
        self.movies.retain(|movie| movie.id != id);
        self.movies.push(NextMovie { id: id.into(), title: title.chars().take(200).collect(), ours });
        if self.movies.len() > MOST_NEXT {
            self.movies.remove(0);
        }
        keep(&self.file, &self.movies);
    }

    pub fn remove(&mut self, id: &str) {
        self.movies.retain(|movie| movie.id != id);
        keep(&self.file, &self.movies);
    }
}

// ---- Secret notes ----

/// Words that wait at a place in a movie until the other one gets there. `print` is the movie's fingerprint.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SecretNote {
    pub at: i64,
    pub duration: i64,
    #[serde(default)]
    pub print: String,
    pub words: String,
    #[serde(default)]
    pub voice: String,
}

impl SecretNote {
    /// The same file, or another copy that is as long.
    fn is_in(&self, duration: i64, print: &str) -> bool {
        !self.print.is_empty() && self.print == print || (self.duration - duration).abs() < 1_000
    }
}

#[derive(Default, Serialize, Deserialize)]
struct Hidden {
    ours: BTreeMap<String, SecretNote>,
    theirs: BTreeMap<String, SecretNote>,
}

/// Nothing tells the viewer about a note before its scene comes: that is what makes it a secret.
pub struct SecretNotes {
    file: PathBuf,
    hidden: Hidden,
}

const MOST_SECRETS: usize = 200;
const MOST_LETTERS: usize = 300;

impl SecretNotes {
    pub fn open(folder: &Path) -> SecretNotes {
        let file = folder.join("secrets.json");
        SecretNotes { hidden: read(&file), file }
    }

    pub fn hide(&mut self, post: &Post, at: i64, duration: i64, print: &str, words: &str) {
        let words: String = words.trim().chars().take(MOST_LETTERS).collect();
        if words.is_empty() {
            return;
        }
        let at = at.clamp(1_000, (duration - 1_000).max(1_000));
        let note = SecretNote { at, duration, print: print.into(), words, voice: String::new() };
        let Ok(text) = serde_json::to_string(&note) else { return };
        self.hidden.ours.insert(post.send("secret", &text, ""), note);
        keep(&self.file, &self.hidden);
    }

    pub fn receive(&mut self, letter: &Letter) {
        // From a newer KetChi, perhaps, if it can't be read.
        let Ok(mut note) = serde_json::from_str::<SecretNote>(&letter.text) else { return };
        if self.hidden.theirs.len() >= MOST_SECRETS || note.words.trim().is_empty() && note.voice.is_empty() {
            return;
        }
        note.words = note.words.chars().take(MOST_LETTERS).collect();
        self.hidden.theirs.insert(letter.id.clone(), note);
        keep(&self.file, &self.hidden);
    }

    /// Takes those between two places of this movie, in order. From now on they are ordinary messages.
    pub fn find(&mut self, post: &Post, from: i64, to: i64, duration: i64, print: &str) -> Vec<SecretNote> {
        let here = |note: &SecretNote| note.at > from && note.at <= to && note.is_in(duration, print);
        let mut found: Vec<(String, SecretNote)> =
            self.hidden.theirs.iter().filter(|(_, note)| here(note)).map(|(id, note)| (id.clone(), note.clone())).collect();
        if found.is_empty() {
            return Vec::new();
        }
        found.sort_by_key(|(_, note)| note.at);
        for (id, note) in &found {
            self.hidden.theirs.remove(id);
            let voice = (!note.voice.is_empty()).then_some(note.voice.as_str());
            post.chat.add(id, &note.words, false, voice);
            post.send("secretFound", "", id);
        }
        keep(&self.file, &self.hidden);
        found.into_iter().map(|(_, note)| note).collect()
    }

    /// The partner has found one of ours. Returns whether there was one.
    pub fn was_found(&mut self, chat: &Chat, id: &str) -> bool {
        let Some(note) = self.hidden.ours.remove(id) else { return false };
        keep(&self.file, &self.hidden);
        chat.add(id, &note.words, true, None);
        true
    }

    /// They were for, or from, somebody else.
    pub fn forget(&mut self) {
        self.hidden = Hidden::default();
        keep(&self.file, &self.hidden);
    }
}

// ---- Hop back in ----

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Unfinished {
    /// `None` for the partner's movie.
    pub path: Option<PathBuf>,
    pub name: String,
    pub position: i64,
    pub duration: i64,
}

/// Movies that somebody had to leave, the newest first.
pub struct UnfinishedList {
    file: PathBuf,
    pub movies: Vec<Unfinished>,
}

const MOST_UNFINISHED: usize = 5;

impl UnfinishedList {
    pub fn open(folder: &Path) -> UnfinishedList {
        let file = folder.join("unfinished.json");
        UnfinishedList { movies: read(&file), file }
    }

    /// Someone who has only just begun, or has seen all but the credits, has nothing to go on with.
    pub fn left(&mut self, movie: Unfinished) {
        let rest = movie.duration - movie.position;
        let needs = if movie.duration < 10 * 60_000 { 10_000 } else { 3 * 60_000 };
        self.movies.retain(|other| other.name != movie.name && (other.path.is_none() || other.path != movie.path));
        if movie.position >= 30_000 && rest >= needs {
            self.movies.insert(0, movie);
            self.movies.truncate(MOST_UNFINISHED);
        }
        keep(&self.file, &self.movies);
    }

    /// The newest one that can still be opened.
    pub fn newest(&self) -> Option<&Unfinished> {
        self.movies.iter().find(|movie| movie.path.as_ref().is_none_or(|path| path.exists()))
    }
}

// ---- Are you still watching? ----

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Step {
    Nothing,
    Ask,
    Pause,
}

/// After a long time without a sign it is time to ask, and without an answer to pause.
pub struct StillThere {
    ask_after: Duration,
    wait_for: Duration,
    last_sign: Instant,
    asked_at: Option<Instant>,
}

impl Default for StillThere {
    fn default() -> Self {
        StillThere::new(Duration::from_secs(90 * 60), Duration::from_secs(90))
    }
}

impl StillThere {
    pub fn new(ask_after: Duration, wait_for: Duration) -> StillThere {
        StillThere { ask_after, wait_for, last_sign: Instant::now(), asked_at: None }
    }

    pub fn is_asking(&self) -> bool {
        self.asked_at.is_some()
    }

    pub fn sign(&mut self) {
        self.last_sign = Instant::now();
        self.asked_at = None;
    }

    /// `left` is how much of the movie remains, in milliseconds.
    pub fn check(&mut self, playing: bool, left: i64) -> Step {
        if !playing {
            self.sign(); // the time begins again when the movie goes on
            return Step::Nothing;
        }
        if let Some(asked) = self.asked_at {
            if asked.elapsed() < self.wait_for {
                return Step::Nothing;
            }
            self.sign();
            return Step::Pause;
        }
        if self.last_sign.elapsed() < self.ask_after || left < 10 * 60_000 {
            return Step::Nothing;
        }
        self.asked_at = Some(Instant::now());
        Step::Ask
    }
}

// ---- What passes between two players ----

/// Something the partner does right now. It isn't kept.
#[derive(Clone, Debug, PartialEq)]
pub enum Live {
    React(String),
    /// Points as parts of the picture's width and height, and whether the line ends.
    Draw(Vec<f32>, bool),
    Hand(f32, f32, bool),
    Count(bool),
    Secret(String),
}

impl Live {
    /// As Call.kt sends them.
    pub fn to_signal(&self) -> Option<String> {
        let part = |value: f32| (value * 1_000.0).round() as i32;
        let json = match self {
            Live::React(what) => json!({ "type": "react", "what": what }),
            Live::Draw(points, ends) => {
                json!({ "type": "draw", "points": points.iter().map(|point| part(*point)).collect::<Vec<_>>(), "ends": ends })
            }
            Live::Hand(x, y, on) => json!({ "type": "hand", "x": part(*x), "y": part(*y), "on": on }),
            Live::Count(on) => json!({ "type": "count", "on": on }),
            Live::Secret(_) => return None,
        };
        Some(json.to_string())
    }

    pub fn from_signal(json: &serde_json::Value) -> Option<Live> {
        let part = |value: &serde_json::Value| Some(value.as_i64()?.clamp(0, 1_000) as f32 / 1_000.0);
        Some(match json["type"].as_str()? {
            "react" => Live::React(json["what"].as_str()?.chars().take(20).collect()),
            "draw" => Live::Draw(json["points"].as_array()?.iter().take(400).filter_map(part).collect(), json["ends"].as_bool()?),
            "hand" => Live::Hand(part(&json["x"])?, part(&json["y"])?, json["on"].as_bool()?),
            "count" => Live::Count(json["on"].as_bool()?),
            _ => return None,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn folder() -> PathBuf {
        let folder = std::env::temp_dir().join(format!("ketchi-extras-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&folder).unwrap();
        folder
    }

    #[test]
    fn a_secret_is_found_once_at_its_place() {
        let (a, b) = (folder(), folder());
        let (ours, theirs) = (Post::start(&a), Post::start(&b));
        let mut hiding = SecretNotes::open(&a);
        hiding.hide(&ours, 60_000, 600_000, "abc", "look behind the door");
        let (id, note) = hiding.hidden.ours.first_key_value().unwrap();
        let letter = Letter { id: id.clone(), kind: "secret".into(), text: serde_json::to_string(note).unwrap(), about: String::new() };

        let mut finding = SecretNotes::open(&b);
        finding.receive(&letter);
        let mut finding = SecretNotes::open(&b); // also after a restart
        assert!(finding.find(&theirs, 0, 59_000, 600_000, "abc").is_empty());
        assert!(finding.find(&theirs, 59_900, 60_100, 100_000, "other").is_empty(), "another movie");
        assert_eq!(finding.find(&theirs, 59_900, 60_100, 600_300, "other")[0].words, "look behind the door");
        assert!(finding.find(&theirs, 0, 600_000, 600_000, "abc").is_empty());
        assert_eq!(theirs.chat.latest(5).len(), 1);
        assert!(hiding.was_found(&ours.chat, &letter.id) && !hiding.was_found(&ours.chat, &letter.id));
        ours.stop();
        theirs.stop();
    }

    #[test]
    fn only_movies_worth_it_can_be_gone_on_with() {
        let mut list = UnfinishedList::open(&folder());
        let movie = |name: &str, position| Unfinished { path: None, name: name.into(), position, duration: 6_000_000 };
        list.left(movie("a", 20_000));
        list.left(movie("b", 5_900_000));
        assert!(list.newest().is_none());
        list.left(movie("a", 1_000_000));
        list.left(movie("a", 2_000_000));
        assert_eq!((list.movies.len(), list.newest().unwrap().position), (1, 2_000_000));
        list.left(movie("a", 5_990_000));
        assert!(list.newest().is_none(), "seen to the end");
    }

    #[test]
    fn asks_and_then_pauses() {
        let mut still = StillThere::new(Duration::from_millis(30), Duration::from_millis(30));
        assert_eq!(still.check(true, i64::MAX), Step::Nothing);
        std::thread::sleep(Duration::from_millis(35));
        assert_eq!(still.check(true, 60_000), Step::Nothing, "almost over");
        assert_eq!(still.check(true, i64::MAX), Step::Ask);
        still.sign();
        assert!(!still.is_asking());
        std::thread::sleep(Duration::from_millis(35));
        assert_eq!(still.check(true, i64::MAX), Step::Ask);
        std::thread::sleep(Duration::from_millis(35));
        assert_eq!(still.check(true, i64::MAX), Step::Pause);
    }

    #[test]
    fn live_signs_look_like_the_phones() {
        let draw = Live::Draw(vec![0.25, 0.5], true);
        let json: serde_json::Value = serde_json::from_str(&draw.to_signal().unwrap()).unwrap();
        assert_eq!(json, json!({ "type": "draw", "points": [250, 500], "ends": true }));
        assert_eq!(Live::from_signal(&json), Some(draw));
        let hand = json!({ "type": "hand", "x": 5_000, "y": -3, "on": true });
        assert_eq!(Live::from_signal(&hand), Some(Live::Hand(1.0, 0.0, true)));
        assert_eq!(Live::from_signal(&json!({ "type": "react" })), None);
    }
}
