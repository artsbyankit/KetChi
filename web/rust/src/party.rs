//! Watching together. The rules are those of `rust/client`, which can't run in a browser because it
//! needs threads and sockets; how drift is corrected comes from the same `ketchi-core`.

use std::cell::RefCell;
use std::collections::VecDeque;
use std::rc::Rc;
use std::time::Duration;

use ketchi_core::{
    correction, target_position, Action, Correction, Signal, Snapshot, Time, POLL_HOLD,
    SAME_LENGTH_MS,
};
use n0_future::time::{sleep, timeout, Instant};
use serde::de::DeserializeOwned;
use tokio::sync::{mpsc, watch};
use wasm_bindgen_futures::spawn_local;

use crate::link::{Link, Trouble};

const RETRY_AFTER: Duration = Duration::from_secs(1);
const SIGNAL_GIVE_UP: Duration = Duration::from_secs(20);
const OFFLINE_LIMIT_MS: i64 = 8_000;
/// How many measurements of the relay's clock count, how soon the first ones follow each other, and the later ones.
const CLOCK_SAMPLES: usize = 12;
const CLOCK_SOON: Duration = Duration::from_millis(700);
const CLOCK_LATER: Duration = Duration::from_secs(30);
/// Just after someone pressed play or jumped, a small jump is hardly seen, and closes a gap that would take
/// a quarter of a minute by playing faster.
const SETTLE_MS: i64 = 5_000;
const SETTLE_AFTER_MS: i64 = 600;
const SETTLE_GAP_MS: i64 = 250;

/// Milliseconds on a clock that never jumps.
fn now() -> i64 {
    thread_local!(static START: Instant = Instant::now());
    START.with(|start| start.elapsed().as_millis() as i64)
}

#[derive(Default)]
struct Shared {
    latest: Option<Snapshot>,
    connected: bool,
    offline_since: Option<i64>,
    room_full: bool,
    /// Actions the relay hasn't confirmed yet. Until it has, older snapshots must not undo them.
    unconfirmed: u32,
    duration: Option<i64>,
    position: i64,
    correcting: bool,
    clock_offset: i64,
    /// How long each question about the relay's clock took, and what it said.
    clock_samples: VecDeque<(i64, i64)>,
    /// The change in the room that we are following, and since when.
    following: Option<(bool, i64)>,
    followed_since: i64,
    settled_at: i64,
    /// The movie has played for both of them, with this movie of the partner's. From then on they are together, also when
    /// one of them pauses and their movies aren't equally long.
    played_with: Option<i64>,
}

impl Shared {
    fn receive(&mut self, snapshot: Snapshot) {
        if self
            .latest
            .as_ref()
            .is_none_or(|latest| snapshot.seq >= latest.seq)
        {
            let theirs = snapshot.partner_duration.filter(|_| snapshot.partner_here);
            if snapshot.playing || self.played_with != theirs {
                self.played_with = theirs.filter(|_| snapshot.playing);
            }
            self.latest = Some(snapshot);
        }
    }

    /// The quickest answer had the least time to be delayed, so it is trusted.
    fn note_clock(&mut self, took: i64, offset: i64) {
        self.clock_samples.push_back((took, offset));
        while self.clock_samples.len() > CLOCK_SAMPLES {
            self.clock_samples.pop_front();
        }
        if let Some((_, offset)) = self.clock_samples.iter().min() {
            self.clock_offset = *offset;
        }
    }

    fn set_connected(&mut self, connected: bool) {
        self.connected = connected;
        self.offline_since = if connected {
            None
        } else {
            self.offline_since.or(Some(now()))
        };
    }

    /// The order of `Status` in the Android app.
    fn status(&self) -> u8 {
        let Some(room) = self.latest.as_ref().filter(|_| self.connected) else {
            return if self.room_full { 5 } else { 0 };
        };
        match (room.partner_duration, self.duration) {
            _ if !room.partner_here => 1,
            (None, _) => 2,
            (Some(theirs), Some(ours))
                if !room.playing
                    && self.played_with != Some(theirs)
                    && (theirs - ours).abs() > SAME_LENGTH_MS =>
            {
                3
            }
            _ => 4,
        }
    }

    fn tick(&mut self, position: i64, buffering: bool) -> [f64; 4] {
        self.position = position;
        let status = f64::from(self.status());
        if self
            .offline_since
            .is_some_and(|since| now() - since > OFFLINE_LIMIT_MS)
        {
            return [0.0, -1.0, 1.0, status];
        }
        let leave = [-1.0, -1.0, 1.0, status];
        let (Some(room), Some(duration)) = (&self.latest, self.duration) else {
            return leave;
        };
        let Some(at) = room
            .position
            .filter(|_| room.ready && self.unconfirmed == 0)
        else {
            return leave;
        };
        let now = now();
        if self.following != Some((room.playing, room.at)) {
            self.following = Some((room.playing, room.at));
            self.followed_since = now;
            self.settled_at = now;
        }
        let (mut seek, mut speed) = (-1.0, 1.0);
        if !buffering || !room.playing {
            let target =
                target_position(room.playing, at, room.at, now + self.clock_offset, duration);
            let settles = room.playing
                && now - self.followed_since < SETTLE_MS
                && now - self.settled_at >= SETTLE_AFTER_MS
                && (position - target).abs() > SETTLE_GAP_MS;
            match correction(room.playing, self.correcting, position, target) {
                Correction::Jump => seek = target as f64,
                Correction::Speed(_) if settles => {
                    self.settled_at = now;
                    seek = target as f64;
                }
                // Rounded, or 1.02 would arrive as 1.0199999809265137.
                Correction::Speed(to) => speed = (f64::from(to) * 100.0).round() / 100.0,
            }
        }
        let playing = room.playing;
        self.correcting = speed != 1.0;
        [f64::from(u8::from(playing)), seek, speed, status]
    }
}

struct Queued {
    action: Action,
    at: i64,
}

impl Queued {
    /// The action as it stands now: a playing movie has moved on since the viewer acted.
    fn current(&self) -> Action {
        match self.action {
            Action::State {
                playing: true,
                position,
            } => Action::State {
                playing: true,
                position: position + now() - self.at,
            },
            ref action => action.clone(),
        }
    }

    fn is_state(&self) -> bool {
        matches!(self.action, Action::State { .. })
    }
}

pub(crate) struct Party {
    room: Rc<Room>,
    actions: mpsc::UnboundedSender<Queued>,
    signals: mpsc::UnboundedSender<String>,
    /// Everything in the background ends when this is dropped.
    _stay: watch::Sender<()>,
}

impl Party {
    pub fn enter(link: &Rc<Link>) -> Option<Party> {
        let path = format!("/rooms/{}/{}", link.partner()?.room, link.client_id());
        let room = Rc::new(Room {
            link: link.clone(),
            path,
            shared: RefCell::default(),
        });
        let (actions, queue) = mpsc::unbounded_channel();
        let (signals, to_send) = mpsc::unbounded_channel();
        let (stay, mut left) = watch::channel(());
        spawn_local({
            let room = room.clone();
            async move {
                tokio::select! {
                    _ = async {
                        tokio::join!(
                            room.listen(),
                            room.keep_clock(),
                            room.send_actions(queue),
                            room.send_signals(to_send),
                            room.receive_signals()
                        )
                    } => {}
                    _ = left.changed() => {}
                }
            }
        });
        Some(Party {
            room,
            actions,
            signals,
            _stay: stay,
        })
    }

    pub fn act(&self, action: Action) {
        let _ = self.actions.send(Queued { action, at: now() });
    }

    pub fn opened(&self, duration: i64, position: i64) {
        let mut shared = self.room.shared.borrow_mut();
        shared.duration = Some(duration);
        shared.position = position;
        self.act(Action::Ready { duration, position });
    }

    pub fn viewer_acted(&self, playing: bool, position: i64) {
        self.room.shared.borrow_mut().unconfirmed += 1;
        self.act(Action::State { playing, position });
    }

    pub fn tick(&self, position: i64, buffering: bool) -> [f64; 4] {
        self.room.shared.borrow_mut().tick(position, buffering)
    }

    pub fn snapshot(&self) -> Option<String> {
        serde_json::to_string(self.room.shared.borrow().latest.as_ref()?).ok()
    }

    pub fn signal(&self, text: String) {
        let _ = self.signals.send(text);
    }

    /// Some browsers stop their clocks while the computer sleeps, so measure again.
    pub fn wake(&self) {
        self.room.shared.borrow_mut().clock_samples.clear();
    }

    pub fn leave(self) {
        let room = self.room.clone();
        spawn_local(async move {
            let _ = room.post(&Action::Leave).await; // if this fails, the relay notices by itself
        });
    }
}

struct Room {
    link: Rc<Link>,
    path: String,
    shared: RefCell<Shared>,
}

impl Room {
    async fn get<T: DeserializeOwned>(&self, path: &str) -> Result<T, Trouble> {
        let hold = POLL_HOLD.as_secs() + 5;
        let answer = self.link.request("GET", path, b"", hold).await?;
        serde_json::from_slice(&answer).map_err(|_| Trouble::Offline)
    }

    async fn post(&self, action: &Action) -> Result<Option<Snapshot>, Trouble> {
        let body = serde_json::to_vec(action).map_err(|_| Trouble::Status(400))?;
        let answer = self.link.request("POST", &self.path, &body, 5).await?;
        serde_json::from_slice(&answer).map_err(|_| Trouble::Offline)
    }

    async fn listen(&self) {
        loop {
            match self.listen_once().await {
                Ok(()) => {}
                Err(trouble) => {
                    let mut shared = self.shared.borrow_mut();
                    shared.set_connected(false);
                    shared.clock_samples.clear();
                    if trouble == Trouble::Status(409) {
                        shared.room_full = true;
                        return;
                    }
                    drop(shared);
                    sleep(RETRY_AFTER).await;
                }
            }
        }
    }

    async fn listen_once(&self) -> Result<(), Trouble> {
        let since = {
            let shared = self.shared.borrow();
            let seen = shared.latest.as_ref().filter(|_| shared.connected);
            seen.map_or(0, |room| room.seq)
        };
        let path = format!("{}?since={since}", self.path);
        let knows_clock = !self.shared.borrow().clock_samples.is_empty();
        let room: Snapshot = if knows_clock {
            self.get(&path).await?
        } else {
            // Both at once, as every question through the helper takes its time.
            let (clock, room) = tokio::join!(self.ask_clock(), self.get(&path));
            clock?;
            room?
        };
        let forgotten = {
            let mut shared = self.shared.borrow_mut();
            shared.set_connected(true);
            let ready = room.ready;
            shared.receive(room);
            // The phone's KetChi restarted, or dropped us while we were offline.
            let position = shared.position;
            shared
                .duration
                .filter(|_| !ready)
                .map(|duration| Action::Ready { duration, position })
        };
        if let Some(action) = forgotten {
            if let Some(room) = self.post(&action).await? {
                self.shared.borrow_mut().receive(room);
            }
        }
        Ok(())
    }

    async fn ask_clock(&self) -> Result<(), Trouble> {
        let sent = now();
        let time: Time = self.get("/time").await?;
        let received = now();
        let took = received - sent;
        let offset = time.now + took / 2 - received;
        self.shared.borrow_mut().note_clock(took, offset);
        Ok(())
    }

    /// Clocks disagree, and a single answer may have been held up on its way. So it keeps asking, soon seldom.
    async fn keep_clock(&self) {
        loop {
            let known = self.shared.borrow().clock_samples.len();
            sleep(if known < CLOCK_SAMPLES {
                CLOCK_SOON
            } else {
                CLOCK_LATER
            })
            .await;
            if known > 0 {
                let _ = self.ask_clock().await;
            }
        }
    }

    /// One at a time and in order. An action that can't get through is sent again until it does.
    async fn send_actions(&self, mut queue: mpsc::UnboundedReceiver<Queued>) {
        let mut waiting = VecDeque::new();
        loop {
            if waiting.is_empty() {
                let Some(queued) = queue.recv().await else {
                    return;
                };
                waiting.push_back(queued);
            }
            while let Ok(queued) = queue.try_recv() {
                waiting.push_back(queued);
            }
            // Of several quick seeks, only the last one matters.
            while waiting.len() > 1 && waiting[0].is_state() && waiting[1].is_state() {
                waiting.pop_front();
                self.shared.borrow_mut().unconfirmed -= 1;
            }
            let result = self.post(&waiting[0].current()).await;
            if result == Err(Trouble::Offline) {
                sleep(RETRY_AFTER).await;
                continue;
            }
            let mut shared = self.shared.borrow_mut();
            if let Ok(Some(room)) = result {
                shared.receive(room);
            }
            if waiting.pop_front().is_some_and(|sent| sent.is_state()) {
                shared.unconfirmed -= 1;
            }
        }
    }

    async fn send_signals(&self, mut queue: mpsc::UnboundedReceiver<String>) {
        let path = format!("{}/signals", self.path);
        while let Some(text) = queue.recv().await {
            let send = async {
                while self.link.request("POST", &path, text.as_bytes(), 5).await
                    == Err(Trouble::Offline)
                {
                    sleep(RETRY_AFTER).await;
                }
            };
            let _ = timeout(SIGNAL_GIVE_UP, send).await;
        }
    }

    async fn receive_signals(&self) {
        let mut after = 0;
        loop {
            let path = format!("{}/signals/{after}", self.path);
            match self.get::<Vec<Signal>>(&path).await {
                Ok(signals) => {
                    for signal in signals {
                        after = after.max(signal.id);
                        self.link.tell("signal", &signal.text);
                    }
                }
                Err(_) => sleep(RETRY_AFTER).await, // offline, or not in the room yet
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn room(playing: bool, position: i64) -> Shared {
        let snapshot = Snapshot {
            seq: 1,
            playing,
            position: Some(position),
            at: now(),
            ready: true,
            partner_here: true,
            partner_duration: Some(60_000),
            partner_joined: 0,
            subtitles: None,
            asks: false,
            partner_asks: false,
            offers: None,
            partner_offers: None,
            partner_said: None,
            pinned: None,
        };
        Shared {
            latest: Some(snapshot),
            connected: true,
            duration: Some(60_000),
            ..Shared::default()
        }
    }

    #[test]
    fn follows_the_room() {
        assert_eq!(
            room(true, 10_000).tick(2_000, false)[..3],
            [1.0, 10_000.0, 1.0]
        );
        assert_eq!(
            room(true, 10_000).tick(10_150, false),
            [1.0, -1.0, 0.98, 4.0]
        );
        assert_eq!(
            room(false, 10_000).tick(10_000, false),
            [0.0, -1.0, 1.0, 4.0]
        );
    }

    #[test]
    fn stays_together_in_a_pause_when_the_movies_are_not_equally_long() {
        let mut shared = Shared {
            duration: Some(60_000),
            connected: true,
            ..Shared::default()
        };
        let mut hear = |seq, playing, theirs| {
            let mut news = room(playing, 10_000).latest.unwrap();
            (news.seq, news.partner_duration) = (seq, Some(theirs));
            shared.receive(news);
            shared.status()
        };
        assert_eq!(hear(1, false, 90_000), 3); // nobody has started yet
        assert_eq!(hear(2, true, 90_000), 4);
        assert_eq!(hear(3, false, 90_000), 4);
        assert_eq!(hear(4, false, 120_000), 3); // the partner opened another movie
    }

    #[test]
    fn closes_a_gap_at_once_after_play_and_only_then() {
        let mut shared = room(true, 10_000);
        assert_eq!(shared.tick(9_600, false)[1], -1.0); // the player is only just starting
        shared.settled_at -= SETTLE_AFTER_MS;
        assert!(shared.tick(9_600, false)[1] >= 10_000.0);
        assert_eq!(shared.tick(9_600, false)[1], -1.0); // it needs a moment to get there
        shared.settled_at -= SETTLE_AFTER_MS;
        shared.followed_since -= SETTLE_MS;
        assert_eq!(shared.tick(9_600, false)[1..3], [-1.0, 1.05]);
    }

    #[test]
    fn trusts_the_quickest_answer_about_the_clock() {
        let mut shared = Shared::default();
        shared.note_clock(500, 130);
        assert_eq!(shared.clock_offset, 130);
        shared.note_clock(180, 5);
        shared.note_clock(400, -90);
        assert_eq!(shared.clock_offset, 5);
        for _ in 0..CLOCK_SAMPLES {
            shared.note_clock(300, 40); // the old ones don't count for ever
        }
        assert_eq!(shared.clock_offset, 40);
    }

    #[test]
    fn our_own_action_is_not_undone_before_it_arrived() {
        let mut shared = room(false, 10_000);
        shared.unconfirmed = 1;
        assert_eq!(shared.tick(30_000, false)[..2], [-1.0, -1.0]);
    }
}
