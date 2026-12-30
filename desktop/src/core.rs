//! Everything behind the window. It runs on a thread of its own: the window sends it commands and shows its `View`.

use std::path::{Path, PathBuf};
use std::sync::mpsc::{channel, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime};

use ketchi_client::Status;
use ketchi_link::{Link, Reach, State};
use serde_json::{json, Value};

use crate::awake::Awake;
use crate::chat::Line;
use crate::extras::{Live, NextList, NextMovie, SecretNotes, Step, StillThere, Unfinished, UnfinishedList};
use crate::planner::{Known, Planner};
use crate::post::{Place, Post};
use crate::store::Settings;
use crate::watch::{Address, Fit, News, Now, Player, Track, Watch, What, WordsLook, WordsSize};

const MOST_LINES: usize = 200;
const EVERY: Duration = Duration::from_millis(100);
const NOTE: Duration = Duration::from_secs(5);
const TYPING: Duration = Duration::from_secs(5);

#[derive(Clone, Debug)]
pub enum Command {
    Invite,
    NewCode,
    Join(String),
    Answer(bool),
    Cancel,
    Forget { messages: bool },
    Choose(PathBuf),
    /// Watch the movie that only the partner has.
    ChooseTheirs,
    Watch,
    Playing(bool),
    Seek(i64),
    Leave,
    Say(String),
    Love(String, bool),
    Typing,
    Volume(f64),
    Track { subtitles: bool, id: Option<i64> },
    Subtitles(PathBuf),
    Fit(Fit),
    /// Something for the partner to see right now.
    Live(Live),
    /// Keeps a message on both screens, or takes it down if it is empty.
    Pin(String),
    /// 3, 2, 1 is over here.
    Counted,
    Date(i64),
    NextAdd(String),
    NextRemove(String),
    Hide { at: i64, words: String },
    CarryOn,
    DeleteMessages,
    /// The viewer is awake.
    Sign,
    Look(Option<bool>),
    Words(WordsLook, WordsSize),
    /// The window is closing.
    Quit,
}

/// What the window shows.
#[derive(Clone, Debug, PartialEq)]
pub struct View {
    pub link: State,
    pub known: Known,
    /// How our movie compares to theirs, once both are known.
    pub matching: Option<ketchi_core::Match>,
    pub movie: Option<PathBuf>,
    pub theirs: bool,
    /// `None` on the first screen.
    pub watching: Option<Status>,
    pub now: Now,
    /// When `now` was true.
    pub seen: Instant,
    pub loading: bool,
    pub waits_for_offer: bool,
    pub pinned: Option<String>,
    pub away: bool,
    pub typing: bool,
    pub tracks: Vec<Track>,
    pub lines: Arc<Vec<Line>>,
    pub unsent: bool,
    /// Counts the partner's messages, so the window can show the new ones.
    pub heard: u64,
    pub volume: f64,
    pub note: Option<String>,
    pub chapters: Arc<Vec<ketchi_core::Chapter>>,
    pub next: Vec<NextMovie>,
    pub carry_on: Option<Unfinished>,
    pub asks_awake: bool,
    /// Always dark, always light, or like the computer.
    pub dark: Option<bool>,
    pub words: (WordsLook, WordsSize),
    /// How much wider than high the movie is.
    pub shape: Option<f32>,
}

#[derive(Clone)]
pub struct Remote {
    commands: Sender<Command>,
    view: Arc<Mutex<View>>,
    live: Arc<Mutex<Vec<Live>>>,
}

impl Remote {
    pub fn send(&self, command: Command) {
        let _ = self.commands.send(command);
    }

    /// What the partner has done since the last time.
    pub fn take_live(&self) -> Vec<Live> {
        std::mem::take(&mut self.live.lock().unwrap())
    }

    pub fn view(&self) -> View {
        self.view.lock().unwrap().clone()
    }
}

struct Core<P> {
    folder: PathBuf,
    settings: Settings,
    link: Link,
    post: Arc<Post>,
    planner: Arc<Planner>,
    player: P,
    movie: Option<PathBuf>,
    theirs: bool,
    watch: Option<Watch>,
    away: bool,
    typing_at: Option<Instant>,
    said_typing_at: Option<Instant>,
    heard: u64,
    note: Option<(String, Instant)>,
    awake: Awake,
    remote: Arc<Mutex<View>>,
    live: Arc<Mutex<Vec<Live>>>,
    next: NextList,
    secrets: SecretNotes,
    unfinished: UnfinishedList,
    still: StillThere,
    /// Up to where we have looked for secret notes.
    looked_until: i64,
    /// Ours, or the partner's while we stream. They come from a thread that reads the file.
    chapters: Arc<Mutex<Arc<Vec<ketchi_core::Chapter>>>>,
    chapters_sent: bool,
    /// What the player says about the movie. It hardly changes, so it's asked for less often.
    about: (Vec<Track>, Option<f32>),
    looked_at: Instant,
}

/// Starts everything. `changed` is called when there is something new to show. The thread ends after `Command::Quit`.
pub fn start<P: Player + Send + 'static>(
    folder: &Path,
    player: P,
    changed: impl Fn() + Send + 'static,
) -> std::io::Result<(Remote, std::thread::JoinHandle<()>)> {
    let settings = Settings::read(folder);
    let link = Link::start(folder)?;
    let (commands, queue) = channel();
    let view = Arc::new(Mutex::new(View {
        link: link.state(),
        known: Known::Nothing,
        matching: None,
        movie: None,
        theirs: false,
        watching: None,
        now: Now::default(),
        seen: Instant::now(),
        loading: false,
        waits_for_offer: false,
        pinned: None,
        away: false,
        typing: false,
        tracks: Vec::new(),
        lines: Arc::default(),
        unsent: false,
        heard: 0,
        volume: settings.volume.unwrap_or(100.0),
        note: None,
        chapters: Arc::default(),
        next: Vec::new(),
        carry_on: None,
        asks_awake: false,
        dark: settings.dark,
        words: Default::default(),
        shape: None,
    }));
    let live = Arc::new(Mutex::new(Vec::new()));
    let mut core = Core {
        folder: folder.to_owned(),
        link,
        post: Post::start(folder),
        planner: Planner::start(),
        player,
        movie: None,
        theirs: false,
        watch: None,
        away: false,
        typing_at: None,
        said_typing_at: None,
        heard: 0,
        note: None,
        awake: Awake::default(),
        remote: view.clone(),
        live: live.clone(),
        next: NextList::open(folder),
        secrets: SecretNotes::open(folder),
        unfinished: UnfinishedList::open(folder),
        still: StillThere::default(),
        looked_until: 0,
        chapters: Arc::default(),
        chapters_sent: false,
        about: Default::default(),
        looked_at: Instant::now(),
        settings,
    };
    if let Some(movie) = core.settings.movie.clone().filter(|movie| movie.exists()) {
        core.choose(movie);
    }
    core.player.set_words(core.settings.words_look, core.settings.words_size);
    let volume = core.settings.volume.unwrap_or(100.0);
    core.player.set_volume(volume);
    let thread = std::thread::spawn(move || core.run(&queue, &changed));
    Ok((Remote { commands, view, live }, thread))
}

impl<P: Player> Core<P> {
    fn run(&mut self, queue: &Receiver<Command>, changed: &dyn Fn()) {
        let mut next = Instant::now();
        let mut looked = (Instant::now(), SystemTime::now());
        loop {
            match queue.recv_timeout(next.saturating_duration_since(Instant::now())) {
                Ok(Command::Quit) | Err(RecvTimeoutError::Disconnected) => break,
                Ok(command) => self.act(command),
                Err(RecvTimeoutError::Timeout) => {}
            }
            next = Instant::now() + EVERY;
            // The clock on the wall went on without us: the computer was asleep, and the connection is gone.
            let slept = looked.1.elapsed().unwrap_or_default().saturating_sub(looked.0.elapsed());
            let late = looked.0.elapsed() > Duration::from_secs(20);
            looked = (Instant::now(), SystemTime::now());
            if slept > Duration::from_secs(10) || late {
                self.link.network_changed();
                self.come_back();
            }
            self.look();
            if self.show() || !self.live.lock().unwrap().is_empty() {
                changed();
            }
        }
        self.leave();
        self.post.stop();
        self.planner.stop();
        std::thread::sleep(Duration::from_millis(400)); // the partner should hear the goodbye
    }

    fn place(&self) -> Option<Place> {
        match self.link.state() {
            State::Paired { reach } if reach != Reach::Offline => Some(Place {
                address: self.link.address(),
                room: self.link.room()?,
                client_id: self.settings.client_id.clone(),
            }),
            _ => None,
        }
    }

    fn act(&mut self, command: Command) {
        match command {
            Command::Invite => self.link.invite(),
            Command::NewCode => self.link.new_code(),
            Command::Join(code) => self.link.join(&code),
            Command::Answer(yes) => self.link.answer(yes),
            Command::Cancel => self.link.cancel(),
            Command::Forget { messages } => {
                self.leave();
                self.link.forget_partner();
                self.post.forget();
                self.secrets.forget();
                if messages {
                    self.post.delete_messages();
                }
            }
            Command::Choose(movie) => self.choose(movie),
            Command::ChooseTheirs => {
                self.theirs = true;
                self.movie = None;
                self.planner.set_movie(None);
            }
            Command::Watch => self.start_watching(None),
            Command::Playing(playing) => {
                if let Some(watch) = &mut self.watch {
                    watch.set_playing(&mut self.player, playing);
                }
            }
            Command::Seek(to) => {
                if let Some(watch) = &mut self.watch {
                    watch.seek(&mut self.player, to);
                }
            }
            Command::Leave => self.leave(),
            Command::Say(words) => self.post.say(&words),
            Command::Love(id, on) => self.post.love(&id, on),
            Command::Typing => {
                if let Some(watch) = &self.watch {
                    if self.said_typing_at.is_none_or(|at| at.elapsed() > Duration::from_secs(2)) {
                        self.said_typing_at = Some(Instant::now());
                        watch.party().send_signal(json!({ "type": "typing" }).to_string());
                    }
                }
            }
            Command::Volume(volume) => {
                self.settings.volume = Some(volume);
                self.player.set_volume(volume);
            }
            Command::Track { subtitles, id } => self.player.choose_track(subtitles, id),
            Command::Subtitles(file) => {
                if let Some(watch) = &self.watch {
                    if !watch.use_subtitles(&mut self.player, &file) {
                        self.tell("That isn't a subtitle file.");
                    }
                }
            }
            Command::Fit(fit) => self.player.set_fit(fit),
            Command::Live(live) => self.signal(live.to_signal()),
            Command::Pin(words) => {
                if let Some(watch) = &self.watch {
                    watch.party().pin(&words);
                }
            }
            Command::Counted => {
                if let Some(watch) = &mut self.watch {
                    watch.set_playing(&mut self.player, true);
                }
            }
            Command::Date(date) => self.planner.set_date(date),
            Command::NextAdd(title) => {
                let title = title.trim();
                if !title.is_empty() {
                    let id = self.post.send("next", title, "");
                    self.next.add(&id, title, true);
                }
            }
            Command::NextRemove(id) => {
                self.next.remove(&id);
                self.post.send("nextDone", "", &id);
            }
            Command::Hide { at, words } => {
                if let Some(duration) = self.watch.as_ref().map(|watch| watch.now.duration).filter(|length| *length > 0) {
                    let print = self.fingerprint();
                    self.secrets.hide(&self.post, at, duration, &print, &words);
                    self.tell(&format!("Hidden at {}. Psst", crate::words::clock(at)));
                }
            }
            Command::DeleteMessages => self.post.delete_messages(),
            Command::CarryOn => {
                if let Some(movie) = self.unfinished.newest().cloned() {
                    match movie.path {
                        Some(path) => self.choose(path),
                        None => self.act(Command::ChooseTheirs),
                    }
                    self.start_watching(Some(movie.position));
                }
            }
            Command::Sign => self.still.sign(),
            Command::Look(dark) => {
                self.settings.dark = dark;
                self.settings.save(&self.folder);
            }
            Command::Words(look, size) => {
                (self.settings.words_look, self.settings.words_size) = (look, size);
                self.settings.save(&self.folder);
                self.player.set_words(look, size);
            }
            Command::Quit => {}
        }
    }

    fn signal(&self, signal: Option<String>) {
        if let (Some(watch), Some(signal)) = (&self.watch, signal) {
            watch.party().send_signal(signal);
        }
    }

    /// Of the movie that we watch.
    fn fingerprint(&self) -> String {
        let theirs = || match self.planner.known() {
            Known::Plan(plan) => plan.partner?.movie,
            _ => None,
        };
        let movie = if self.theirs { theirs() } else { self.planner.movie() };
        movie.map(|movie| movie.fingerprint).unwrap_or_default()
    }

    /// What the partner's movie is called.
    fn their_name(&self) -> String {
        match self.planner.known() {
            Known::Plan(plan) => plan.partner.and_then(|partner| partner.movie).map(|movie| movie.name).unwrap_or_default(),
            _ => String::new(),
        }
    }

    fn choose(&mut self, movie: PathBuf) {
        self.leave();
        self.theirs = false;
        self.planner.set_movie(Some(movie.clone()));
        self.settings.movie = Some(movie.clone());
        self.settings.save(&self.folder);
        self.movie = Some(movie);
    }

    fn start_watching(&mut self, at: Option<i64>) {
        if self.watch.is_some() {
            return;
        }
        let Some(room) = self.link.room() else { return };
        let what = match &self.movie {
            _ if self.theirs => What::Theirs,
            Some(movie) if movie.exists() => What::Ours(movie.clone()),
            Some(_) => {
                self.movie = None;
                self.planner.set_movie(None);
                return self.tell("That movie isn't there any more. Choose it again.");
            }
            None => return,
        };
        let at = at.unwrap_or_else(|| self.movie.as_ref().map_or(0, |movie| self.settings.place(movie)));
        let address = Address { relay: &self.link.address(), room: &room, client_id: &self.settings.client_id };
        self.watch = Some(Watch::join(&address, what, &mut self.player, at, &self.folder));
        self.planner.set_watching(true);
        self.still.sign();
        self.looked_until = at;
        self.chapters_sent = false;
        // Each visit has its own, so a slow disk can't bring the last movie's chapters.
        self.chapters = Arc::default();
        if let (false, Some(movie)) = (self.theirs, self.movie.clone()) {
            let chapters = self.chapters.clone();
            std::thread::spawn(move || {
                let found = std::fs::File::open(movie).and_then(ketchi_core::chapters);
                *chapters.lock().unwrap() = Arc::new(found.unwrap_or_default());
            });
        }
        self.away = false;
        self.typing_at = None;
    }

    fn remember_place(&mut self) {
        let Some(watch) = &self.watch else { return };
        if watch.now.duration > 0 {
            let path = if self.theirs { None } else { self.movie.clone() };
            let name = path.as_ref().and_then(|path| path.file_name()).map(|name| name.to_string_lossy().into_owned());
            let name = name.unwrap_or_else(|| self.their_name());
            self.unfinished.left(Unfinished { path, name, position: watch.now.position, duration: watch.now.duration });
        }
        if let (What::Ours(movie), true) = (watch.what(), watch.now.duration > 0) {
            let place = if watch.now.ended { watch.now.duration } else { watch.now.position };
            self.settings.left(movie, place, watch.now.duration);
        }
        self.settings.save(&self.folder);
    }

    fn leave(&mut self) {
        self.remember_place();
        if let Some(watch) = self.watch.take() {
            watch.leave(&mut self.player);
        }
        self.planner.set_watching(false);
        self.awake.keep(false);
    }

    /// After the computer slept, times that were measured before are worth nothing. A fresh visit measures them again.
    fn come_back(&mut self) {
        if let Some(watch) = &self.watch {
            let at = watch.now.position;
            self.leave();
            self.start_watching(Some(at));
        }
    }

    fn tell(&mut self, words: &str) {
        self.note = Some((words.to_owned(), Instant::now()));
    }

    fn look(&mut self) {
        let place = self.place();
        if let Some(room) = self.link.room().filter(|room| self.settings.room.as_ref() != Some(room)) {
            if self.settings.room.is_some() {
                self.post.forget(); // those letters were for the last partner
                self.secrets.forget();
            }
            self.settings.room = Some(room);
            self.settings.save(&self.folder);
        }
        self.planner.set_place(place.clone());
        self.post.set_place(place);

        for letter in self.post.take_news() {
            match letter.kind.as_str() {
                "say" | "voice" => {
                    self.heard += 1;
                    self.typing_at = None;
                }
                // Their own TV would like to connect to us, too. This KetChi can't do that yet, so they shouldn't wait.
                "next" => {
                    self.next.add(&letter.id, &letter.text, false);
                    self.tell(&format!("New on your list: {}", letter.text));
                }
                "nextDone" => self.next.remove(&letter.about),
                "secret" => self.secrets.receive(&letter), // and not a word about it
                "secretFound" => {
                    if self.secrets.was_found(&self.post.chat, &letter.about) {
                        self.tell("Your bunny found your secret note 🩵");
                    }
                }
                "tvAsk" => {
                    self.post.send("tvNo", &letter.text, "");
                }
                // Neither can it take a whole movie ahead of time.
                "ahead" => {
                    self.post.send("aheadNo", "", &letter.id);
                    self.tell("Your bunny wanted to send a movie ahead. That only works between phones so far.");
                }
                _ => {}
            }
        }
        self.follow();
    }

    fn follow(&mut self) {
        let Some(watch) = &mut self.watch else { return };
        watch.follow(&mut self.player);
        if watch.may_be_old() {
            if let Some(words) = self.post.take_for_old_partner() {
                watch.party().say(&words);
            }
        }
        if !watch.partner_is_here() {
            self.away = false;
        }
        for words in std::mem::take(&mut watch.said) {
            self.post.chat.add("", &words, false, None);
            self.heard += 1;
        }
        let now = watch.now;
        let here = watch.partner_is_here();
        let playing = now.playing && !now.ended;
        let chapters = self.chapters.lock().unwrap().clone();
        // Whoever streams can't read them from the file.
        if here && !self.theirs && watch.shares() && !self.chapters_sent && !chapters.is_empty() {
            self.chapters_sent = true;
            if let Ok(list) = serde_json::to_string(&*chapters) {
                watch.party().send_signal(json!({ "type": "chapters", "list": list }).to_string());
            }
        } else if !here {
            self.chapters_sent = false;
        }
        match self.still.check(playing, now.duration - now.position) {
            Step::Pause => {
                watch.set_playing(&mut self.player, false);
                watch.party().send_signal(json!({ "type": "asleep", "at": now.position }).to_string());
                self.note = Some((format!("Paused at {}, so you don't miss anything. Sleep tight", crate::words::clock(now.position)), Instant::now()));
            }
            Step::Ask | Step::Nothing => {}
        }
        let news = std::mem::take(&mut watch.news);
        let signals = watch.party().take_signals();
        self.awake.keep(playing);
        self.look_for_secrets(&now);
        for signal in signals {
            if let Ok(signal) = serde_json::from_str(&signal) {
                self.hear_signal(&signal);
            }
        }
        for one in news {
            match one {
                News::PartnerGone => self.tell("Your bunny hopped off. The movie goes on."),
                News::Sharing => self.tell("Your bunny watches it from your computer."),
                News::PartnerSubtitles => self.tell("These are your bunny's subtitles."),
                News::CannotOpen => {
                    self.leave();
                    self.tell("KetChi can't open this movie.");
                }
                News::RoomFull => {
                    self.leave();
                    self.tell("Two people are already in.");
                }
            }
        }
    }

    fn look_for_secrets(&mut self, now: &Now) {
        let (from, to) = match now {
            Now { duration: 0, .. } => return,
            Now { ended: true, .. } => (-1, i64::MAX),
            Now { playing: true, position, .. } if (1..=1_500).contains(&(position - self.looked_until)) => (self.looked_until, *position),
            _ => {
                self.looked_until = now.position;
                return;
            }
        };
        self.looked_until = now.position;
        let print = self.fingerprint();
        let found = self.secrets.find(&self.post, from, to, now.duration, &print);
        self.live.lock().unwrap().extend(found.into_iter().map(|note| Live::Secret(note.words)));
    }

    /// The phones use these for calls, too. Those come later.
    fn hear_signal(&mut self, signal: &Value) {
        let answer = |watch: &Option<Watch>, answer: Value| {
            if let Some(watch) = watch {
                watch.party().send_signal(answer.to_string());
            }
        };
        match signal["type"].as_str() {
            Some("ring") => {
                answer(&self.watch, json!({ "type": "end" }));
                self.tell("Your bunny tried to call. Calls don't work on the computer yet.");
            }
            // The internet is too slow for our movie. Making a smaller copy isn't possible here yet.
            Some("lighter?") => answer(&self.watch, json!({ "type": "lighter", "parts": 0, "cannot": true })),
            Some("asleep") => {
                let at = crate::words::clock(signal["at"].as_i64().unwrap_or(0));
                self.tell(&format!("Your bunny may have fallen asleep. Paused at {at}."));
            }
            Some("chapters") if self.theirs => {
                if let Some(Ok(list)) = signal["list"].as_str().map(serde_json::from_str) {
                    *self.chapters.lock().unwrap() = Arc::new(list);
                }
            }
            Some("typing") => self.typing_at = Some(Instant::now()),
            Some("away") => self.away = signal["on"] == true,
            // Spoken at their TV.
            Some("chat") => {
                if let Some(words) = signal["words"].as_str() {
                    let words: String = words.chars().take(2_000).collect();
                    self.post.chat.add(signal["id"].as_str().unwrap_or_default(), &words, false, None);
                    self.heard += 1;
                }
            }
            _ => self.live.lock().unwrap().extend(Live::from_signal(signal)),
        }
    }

    /// Returns whether there is anything new.
    fn show(&mut self) -> bool {
        if self.note.as_ref().is_some_and(|(_, at)| at.elapsed() > NOTE) {
            self.note = None;
        }
        if self.looked_at.elapsed() > Duration::from_millis(700) {
            self.looked_at = Instant::now();
            self.about = if self.watch.is_some() { (self.player.tracks(), self.player.shape()) } else { Default::default() };
        }
        let watch = self.watch.as_ref();
        let mut view = View {
            link: self.link.state(),
            matching: self.planner.matching(),
            known: self.planner.known(),
            movie: self.movie.clone(),
            theirs: self.theirs,
            watching: watch.map(|watch| watch.status),
            now: watch.map_or(Now::default(), |watch| watch.now),
            seen: watch.map_or_else(Instant::now, |watch| watch.seen),
            loading: watch.is_some_and(Watch::is_loading),
            waits_for_offer: watch.is_some_and(Watch::waits_for_offer),
            pinned: watch.and_then(|watch| watch.party().pinned()).map(|pinned| pinned.text),
            away: self.away,
            typing: self.typing_at.is_some_and(|at| at.elapsed() < TYPING),
            tracks: if watch.is_some() { self.about.0.clone() } else { Vec::new() },
            lines: self.post.chat.shown(MOST_LINES),
            unsent: self.post.is_waiting(),
            heard: self.heard,
            volume: self.settings.volume.unwrap_or(100.0),
            note: self.note.as_ref().map(|(words, _)| words.clone()),
            chapters: if watch.is_some() { self.chapters.lock().unwrap().clone() } else { Arc::default() },
            next: self.next.movies.clone(),
            carry_on: self.unfinished.newest().cloned(),
            asks_awake: watch.is_some() && self.still.is_asking(),
            dark: self.settings.dark,
            words: (self.settings.words_look, self.settings.words_size),
            shape: self.about.1,
        };
        let mut last = self.remote.lock().unwrap();
        // Nothing has to be drawn again just because time has passed.
        let seen = std::mem::replace(&mut view.seen, last.seen);
        let changed = view != *last;
        view.seen = seen;
        *last = view;
        changed
    }
}
