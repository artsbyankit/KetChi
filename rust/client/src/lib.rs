//! Keeps one phone in step with its partner.
//!
//! The app calls [`Party::tick`] about ten times a second with what its player is doing, and gets
//! back what the player should do. All networking happens on a background thread.

mod circle;
mod clock;
mod loose;
mod mail;
mod plan;
mod signals;
mod stream;

use std::collections::VecDeque;
use std::io;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use ketchi_core::{
    correction, target_position, Action, Correction, IceServer, Pinned, Snapshot, SubtitleFormat,
    SubtitlesInfo, Time, MAX_SAID, POLL_HOLD, SAME_LENGTH_MS,
};
use reqwest::StatusCode;
use tokio::sync::{mpsc, Notify};

pub use circle::{Circle, Order, Presence, MOST_GUESTS};
pub use stream::{MovieReader, ReadMovie};

pub use mail::{receive_mail, send_mail, MailError};
pub use plan::{fingerprint, update_plan, PlanError};

const POLL_TIMEOUT: Duration = POLL_HOLD.saturating_add(Duration::from_secs(5));
const ACTION_TIMEOUT: Duration = Duration::from_secs(5);
const SUBTITLES_TIMEOUT: Duration = Duration::from_secs(60);
const RETRY_AFTER: Duration = Duration::from_secs(1);
/// How long leaving waits for messages that are still on their way.
const LAST_WORDS: Duration = Duration::from_secs(2);
/// By now the relay has paused the partner, so stop playing on alone.
const OFFLINE_LIMIT_MS: i64 = 8_000;
const CLOCK_CHECK_MS: i64 = 5 * 60 * 1000;

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Status {
    Connecting,
    WaitingForPartner,
    PartnerOpening,
    DifferentLengths,
    Together,
    RoomFull,
}

/// What the player should do now.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Tick {
    pub playing: Option<bool>,
    pub seek: Option<i64>,
    pub speed: f32,
    pub status: Status,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Subtitles {
    pub format: SubtitleFormat,
    pub content: Vec<u8>,
}

/// Subtitles travel separately from actions, so a slow transfer never holds up a pause.
#[derive(Default)]
struct SubtitleExchange {
    ours: Option<Subtitles>,
    ours_sent: bool,
    offered: Option<SubtitlesInfo>,
    fetched_version: Option<i64>,
    fetched: Option<Subtitles>,
    /// `fetched` has been handed to the app.
    taken: bool,
}

enum Transfer {
    Send(Subtitles),
    Fetch(SubtitlesInfo),
}

impl SubtitleExchange {
    fn next(&self) -> Option<Transfer> {
        match (&self.ours, self.offered) {
            (Some(ours), _) if !self.ours_sent => Some(Transfer::Send(ours.clone())),
            (None, Some(offered)) if self.fetched_version != Some(offered.version) => {
                Some(Transfer::Fetch(offered))
            }
            _ => None,
        }
    }
}

#[derive(Default)]
struct Shared {
    latest: Option<Snapshot>,
    connected: bool,
    offline_since: Option<i64>,
    room_full: bool,
    /// Actions the relay hasn't confirmed yet. Until it has, older snapshots must not undo them.
    unconfirmed: u32,
    /// The last state of ours that went to the relay, to tell it from the partner's.
    sent: Option<(bool, i64)>,
    /// How often the partner has gone, or closed the movie.
    absences: u32,
    /// For a guest among several, whom the others don't wait for.
    loose: Option<loose::Loose>,
    duration: Option<i64>,
    position: i64,
    /// The player's speed is changed to close a gap.
    correcting: bool,
    clock_offset: i64,
    subtitles: SubtitleExchange,
    /// We want to stream the movie from the partner.
    asks: bool,
    /// Our movie and its size, when the partner may stream it.
    offer: Option<(ReadMovie, u64)>,
    /// The last message from the partner that the app has shown.
    heard: Option<i64>,
    /// About the video call, waiting for the app.
    signals: Vec<String>,
    /// How many of our own are still on their way.
    signals_unsent: usize,
    ice_servers: Vec<IceServer>,
    /// We are saying goodbye. Asking for news now would bring us back into the room.
    leaving: bool,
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
            self.subtitles.offered = snapshot.subtitles;
            let theirs = snapshot.partner_duration.filter(|_| snapshot.partner_here);
            if snapshot.playing || self.played_with != theirs {
                self.played_with = theirs.filter(|_| snapshot.playing);
            }
            let ready = |room: &Snapshot| room.partner_here && room.partner_duration.is_some();
            let left = |room: &Snapshot| {
                ready(room)
                    && (!ready(&snapshot) || room.partner_joined != snapshot.partner_joined)
            };
            if self.latest.as_ref().is_some_and(left) {
                self.absences += 1;
            }
            self.latest = Some(snapshot);
        }
    }

    fn set_connected(&mut self, connected: bool) {
        self.connected = connected;
        self.offline_since = if connected {
            None
        } else {
            self.offline_since.or(Some(clock::now()))
        };
    }

    fn status(&self) -> Status {
        let Some(room) = self.latest.as_ref().filter(|_| self.connected) else {
            return if self.room_full {
                Status::RoomFull
            } else {
                Status::Connecting
            };
        };
        match (room.partner_duration, self.duration) {
            _ if !room.partner_here => Status::WaitingForPartner,
            (None, _) => Status::PartnerOpening,
            (Some(theirs), Some(ours))
                if !room.playing
                    && self.played_with != Some(theirs)
                    && (theirs - ours).abs() > SAME_LENGTH_MS =>
            {
                Status::DifferentLengths
            }
            _ => Status::Together,
        }
    }
}


pub struct Party {
    shared: Arc<Mutex<Shared>>,
    actions: mpsc::UnboundedSender<Queued>,
    subtitles_changed: Arc<Notify>,
    offered: Arc<Notify>,
    movie_requests: mpsc::UnboundedSender<stream::Request>,
    signals: mpsc::UnboundedSender<String>,
    passing: mpsc::UnboundedSender<stream::Passing>,
}

struct Queued {
    action: Action,
    at: i64,
}

impl Queued {
    fn new(action: Action) -> Self {
        Queued {
            action,
            at: clock::now(),
        }
    }

    /// The action as it stands now: a playing movie has moved on since the viewer acted.
    fn current(&self) -> Action {
        match self.action {
            Action::State {
                playing: true,
                position,
            } => Action::State {
                playing: true,
                position: position + clock::now() - self.at,
            },
            ref action => action.clone(),
        }
    }

    fn is_state(&self) -> bool {
        matches!(self.action, Action::State { .. })
    }
}

fn lock(shared: &Mutex<Shared>) -> MutexGuard<'_, Shared> {
    shared.lock().unwrap()
}

impl Party {
    pub fn join(relay_url: &str, code: &str, client_id: &str) -> Party {
        let shared = Arc::new(Mutex::new(Shared::default()));
        let (actions, queue) = mpsc::unbounded_channel();
        let (movie_requests, wanted_pieces) = mpsc::unbounded_channel();
        let (signals, signals_to_send) = mpsc::unbounded_channel();
        let subtitles_changed = Arc::new(Notify::new());
        let offered = Arc::new(Notify::new());
        let (passing, to_pass) = mpsc::unbounded_channel();
        let connection = Connection {
            http: reqwest::Client::builder()
                .connect_timeout(Duration::from_secs(10))
                .build()
                .expect("the HTTP client has fixed, valid settings"),
            time_url: format!("{relay_url}/time"),
            ice_url: format!("{relay_url}/ice"),
            room_url: format!("{relay_url}/rooms/{code}/{client_id}"),
            shared: shared.clone(),
            subtitles_changed: subtitles_changed.clone(),
            offered: offered.clone(),
        };
        std::thread::spawn(move || {
            tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
                .expect("could not start the network thread")
                .block_on(connection.run(queue, wanted_pieces, to_pass, signals_to_send));
        });
        Party {
            shared,
            actions,
            subtitles_changed,
            offered,
            movie_requests,
            signals,
            passing,
        }
    }

    /// We don't have the movie: ask the partner to stream it.
    pub fn ask_for_movie(&self) {
        lock(&self.shared).asks = true;
        let _ = self.actions.send(Queued::new(Action::Ask));
    }

    /// Whether the partner has asked, and we haven't said yes.
    pub fn partner_asks(&self) -> bool {
        let shared = lock(&self.shared);
        shared.offer.is_none() && shared.latest.as_ref().is_some_and(|room| room.partner_asks)
    }

    /// Lets the partner stream our movie for the rest of this party.
    pub fn offer_movie(&self, size: u64, read: ReadMovie) {
        lock(&self.shared).offer = Some((read, size));
        let _ = self.actions.send(Queued::new(Action::Offer { size }));
        self.offered.notify_one();
    }

    /// Hands the movie that we may stream here on to someone in another room, without keeping it. For a phone between
    /// its own TV and the partner.
    pub fn pass_movie(&self, to: &Party, size: u64) {
        // The partner asks for several pieces at once, and each one is fetched as soon as it is asked for. One after the other,
        // every piece would wait for all those before it, and on slow Wi-Fi the partner's movie would stop all the time.
        let passing = self.passing.clone();
        to.offer_movie(
            size,
            Arc::new(move |from, _| {
                let (reply, answer) = std::sync::mpsc::channel();
                let _ = passing.send(stream::Passing { from, reply });
                answer
                    .recv_timeout(stream::PASS_FOR)
                    .map_err(|_| io::ErrorKind::TimedOut.into())
            }),
        );
    }

    /// The size of the partner's movie, once they let us stream it.
    pub fn offered_size(&self) -> Option<u64> {
        let shared = lock(&self.shared);
        shared.latest.as_ref().and_then(|room| room.partner_offers)
    }

    /// Shows the partner a short message.
    pub fn say(&self, text: &str) {
        let text = text.trim().chars().take(MAX_SAID).collect::<String>();
        if !text.is_empty() {
            let _ = self.actions.send(Queued::new(Action::Say { text }));
        }
    }

    /// Keeps a message on both screens until either of them takes it down.
    pub fn pin(&self, text: &str) {
        let text = text.trim().chars().take(MAX_SAID).collect::<String>();
        let action = if text.is_empty() {
            Action::Unpin
        } else {
            Action::Pin { text }
        };
        let _ = self.actions.send(Queued::new(action));
    }

    pub fn pinned(&self) -> Option<Pinned> {
        lock(&self.shared).latest.as_ref()?.pinned.clone()
    }

    /// The partner's message, once each time a new one arrives.
    pub fn take_message(&self) -> Option<String> {
        let mut shared = lock(&self.shared);
        let said = shared.latest.as_ref()?.partner_said.clone()?;
        (shared.heard.replace(said.id) != Some(said.id)).then_some(said.text)
    }

    pub fn movie_reader(&self) -> MovieReader {
        MovieReader {
            requests: self.movie_requests.clone(),
        }
    }

    /// The player has opened the movie.
    pub fn opened(&self, duration: i64, position: i64) {
        let mut shared = lock(&self.shared);
        shared.duration = Some(duration);
        shared.position = position;
        let _ = self
            .actions
            .send(Queued::new(Action::Ready { duration, position }));
    }

    /// The viewer pressed play or pause, or moved to another point.
    pub fn viewer_acted(&self, playing: bool, position: i64) {
        lock(&self.shared).unconfirmed += 1;
        let _ = self
            .actions
            .send(Queued::new(Action::State { playing, position }));
    }

    /// Pauses or resumes for both, without anyone losing their place. For when this phone has to
    /// wait for a streamed movie and may not be where the party is.
    pub fn hold(&self, playing: bool) {
        let position = {
            let shared = lock(&self.shared);
            let (Some(room), Some(duration)) = (&shared.latest, shared.duration) else {
                return;
            };
            let Some(position) = room.position else {
                return;
            };
            let relay_now = clock::now() + shared.clock_offset;
            target_position(room.playing, position, room.at, relay_now, duration)
        };
        self.viewer_acted(playing, position);
    }

    /// Among several people nobody waits for this phone. When it has to load, it goes on where it is for a while before it
    /// jumps to the others; otherwise a slow connection would only ever load.
    pub fn follow_loosely(&self, on: bool) {
        let mut shared = lock(&self.shared);
        if on != shared.loose.is_some() {
            shared.loose = on.then(Default::default);
        }
    }

    /// Sends our subtitles to the partner. We then keep ours, whatever the partner has.
    pub fn share_subtitles(&self, subtitles: Subtitles) {
        let mut shared = lock(&self.shared);
        shared.subtitles.ours = Some(subtitles);
        shared.subtitles.ours_sent = false;
        self.subtitles_changed.notify_one();
    }

    /// The partner's subtitles, once each time new ones arrive.
    pub fn take_subtitles(&self) -> Option<Subtitles> {
        let exchange = &mut lock(&self.shared).subtitles;
        if exchange.taken {
            return None;
        }
        exchange.taken = exchange.fetched.is_some();
        exchange.fetched.clone()
    }

    pub fn tick(&self, position: i64, buffering: bool) -> Tick {
        let mut shared = lock(&self.shared);
        shared.position = position;
        let mut tick = Tick {
            playing: None,
            seek: None,
            speed: 1.0,
            status: shared.status(),
        };

        if shared
            .offline_since
            .is_some_and(|since| clock::now() - since > OFFLINE_LIMIT_MS)
        {
            tick.playing = Some(false);
            return tick;
        }
        let (Some(room), Some(duration)) = (&shared.latest, shared.duration) else {
            return tick;
        };
        let Some(room_position) = room
            .position
            .filter(|_| room.ready && shared.unconfirmed == 0)
        else {
            return tick;
        };
        tick.playing = Some(room.playing);
        let mut loose = shared.loose;
        if let (Some(loose), true) = (&mut loose, room.playing) {
            let relay_now = clock::now() + shared.clock_offset;
            let target = target_position(true, room_position, room.at, relay_now, duration);
            loose.follow(clock::now(), buffering, target - position);
        }
        // While playing, jumping would only start the loading over. While paused it's needed once.
        if !buffering || !room.playing {
            let relay_now = clock::now() + shared.clock_offset;
            let target = target_position(room.playing, room_position, room.at, relay_now, duration);
            match correction(room.playing, shared.correcting, position, target) {
                Correction::Jump
                    if room.playing
                        && loose
                            .as_mut()
                            .is_some_and(|loose| !loose.may_jump(clock::now(), target - position)) =>
                {
                    tick.speed = if target > position { 1.05 } else { 0.95 };
                }
                Correction::Jump => tick.seek = Some(target),
                Correction::Speed(speed) => tick.speed = speed,
            }
        }
        shared.correcting = tick.speed != 1.0;
        shared.loose = loose;
        tick
    }

    /// Tells the relay we're going. The background thread then finishes by itself.
    pub fn leave(self) {
        let _ = self.actions.send(Queued::new(Action::Leave));
    }
}

#[derive(Clone)]
struct Connection {
    http: reqwest::Client,
    time_url: String,
    ice_url: String,
    room_url: String,
    shared: Arc<Mutex<Shared>>,
    subtitles_changed: Arc<Notify>,
    offered: Arc<Notify>,
}

impl Connection {
    fn offered_size(&self) -> Option<u64> {
        let shared = lock(&self.shared);
        shared.latest.as_ref().and_then(|room| room.partner_offers)
    }

    fn movie_to_send(&self) -> Option<ReadMovie> {
        lock(&self.shared)
            .offer
            .as_ref()
            .map(|(read, _)| read.clone())
    }

    async fn run(
        self,
        queue: mpsc::UnboundedReceiver<Queued>,
        wanted_pieces: mpsc::UnboundedReceiver<stream::Request>,
        to_pass: mpsc::UnboundedReceiver<stream::Passing>,
        signals_to_send: mpsc::UnboundedReceiver<String>,
    ) {
        tokio::select! {
            _ = self.listen() => {}
            _ = self.send_actions(queue) => {}
            _ = self.exchange_subtitles() => {}
            _ = self.fetch_movie(wanted_pieces) => {}
            _ = self.pass_pieces(to_pass) => {}
            _ = self.send_signals(signals_to_send) => {}
            _ = self.receive_signals() => {}
            _ = async {
                self.offered.notified().await;
                self.send_movie().await
            } => {}
        }
    }

    /// Follows the room until it turns out to be full.
    async fn listen(&self) {
        let mut clock_checked = None;
        loop {
            match self.listen_once(&mut clock_checked).await {
                Ok(()) => {}
                Err(error) if error.status() == Some(StatusCode::CONFLICT) => {
                    let mut shared = lock(&self.shared);
                    shared.room_full = true;
                    shared.set_connected(false);
                    return;
                }
                Err(_) => {
                    lock(&self.shared).set_connected(false);
                    clock_checked = None;
                    tokio::time::sleep(RETRY_AFTER).await;
                }
            }
        }
    }

    async fn listen_once(&self, clock_checked: &mut Option<i64>) -> reqwest::Result<()> {
        if clock_checked.is_none_or(|at| clock::now() - at > CLOCK_CHECK_MS) {
            self.sync_clock().await?;
            *clock_checked = Some(clock::now());
        }
        let since = {
            let shared = lock(&self.shared);
            // Until we're connected, ask for an answer right away instead of waiting for a change.
            let seen = shared.latest.as_ref().filter(|_| shared.connected);
            seen.map_or(0, |room| room.seq)
        };
        let url = format!("{}?since={since}", self.room_url);
        let room: Snapshot = self
            .http
            .get(url)
            .timeout(POLL_TIMEOUT)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;

        if lock(&self.shared).leaving {
            return std::future::pending().await; // it ends together with the goodbye
        }
        let mut forgotten = Vec::new();
        {
            let mut shared = lock(&self.shared);
            shared.set_connected(true);
            if shared.asks && !room.asks {
                forgotten.push(Action::Ask);
            }
            if let (Some((_, size)), None) = (&shared.offer, room.offers) {
                forgotten.push(Action::Offer { size: *size });
            }
            let ready = room.ready;
            shared.receive(room);
            if !ready && shared.duration.is_some() {
                // Perhaps a new room, which has never seen our subtitles.
                shared.subtitles.ours_sent = false;
            }
            self.subtitles_changed.notify_one();
            // The relay restarted, or dropped us while we were offline.
            if let Some(duration) = shared.duration.filter(|_| !ready) {
                let position = shared.position;
                forgotten.push(Action::Ready { duration, position });
            }
        }
        for action in forgotten {
            match self.post(&action).await {
                Ok(Some(room)) => lock(&self.shared).receive(room),
                // The relay is there, but doesn't want this. Asking again won't help.
                Err(error) if error.status() == Some(StatusCode::BAD_REQUEST) => {}
                Err(error) => return Err(error),
                Ok(None) => {}
            }
        }
        Ok(())
    }

    /// Phone clocks disagree, so measure the relay's clock and trust the fastest reply.
    async fn sync_clock(&self) -> reqwest::Result<()> {
        let mut fastest = i64::MAX;
        for _ in 0..5 {
            let sent = clock::now();
            let time: Time = self
                .http
                .get(&self.time_url)
                .timeout(ACTION_TIMEOUT)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let received = clock::now();
            if received - sent < fastest {
                fastest = received - sent;
                lock(&self.shared).clock_offset = time.now + fastest / 2 - received;
            }
        }
        Ok(())
    }

    /// Sends actions one at a time and in order, until the viewer leaves. An action that can't get
    /// through is sent again until it does, so a pause pressed during an outage isn't lost.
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
            if waiting
                .iter()
                .any(|queued| matches!(queued.action, Action::Leave))
            {
                // "I'm hanging up" has to arrive first.
                let sent = async {
                    while lock(&self.shared).signals_unsent > 0 {
                        tokio::time::sleep(Duration::from_millis(20)).await;
                    }
                };
                let _ = tokio::time::timeout(LAST_WORDS, sent).await;
                lock(&self.shared).leaving = true;
                let _ = self.post(&Action::Leave).await; // if this fails, the relay notices by itself
                return;
            }
            // Of several quick seeks, only the last one matters.
            while waiting.len() > 1 && waiting[0].is_state() && waiting[1].is_state() {
                waiting.pop_front();
                lock(&self.shared).unconfirmed -= 1;
            }

            let action = waiting[0].current();
            if let Action::State { playing, position } = action {
                lock(&self.shared).sent = Some((playing, position));
            }
            let result = self.post(&action).await;
            if result.as_ref().is_err_and(|error| error.status().is_none()) {
                tokio::time::sleep(RETRY_AFTER).await;
                continue;
            }
            let mut shared = lock(&self.shared);
            if let Ok(Some(room)) = result {
                shared.receive(room);
            }
            if waiting.pop_front().is_some_and(|sent| sent.is_state()) {
                shared.unconfirmed -= 1;
            }
        }
    }

    async fn exchange_subtitles(&self) {
        loop {
            let next = lock(&self.shared).subtitles.next();
            let result = match next {
                None => {
                    self.subtitles_changed.notified().await;
                    continue;
                }
                Some(Transfer::Send(subtitles)) => self.send_subtitles(subtitles).await,
                Some(Transfer::Fetch(offered)) => self.fetch_subtitles(offered).await,
            };
            if result.is_err() {
                tokio::time::sleep(RETRY_AFTER).await;
            }
        }
    }

    async fn send_subtitles(&self, subtitles: Subtitles) -> reqwest::Result<()> {
        let url = format!(
            "{}/subtitles/{}",
            self.room_url,
            subtitles.format.extension()
        );
        // If the relay refuses them, sending the same file again won't help.
        self.http
            .post(url)
            .timeout(SUBTITLES_TIMEOUT)
            .body(subtitles.content)
            .send()
            .await?;
        lock(&self.shared).subtitles.ours_sent = true;
        Ok(())
    }

    async fn fetch_subtitles(&self, offered: SubtitlesInfo) -> reqwest::Result<()> {
        let url = format!("{}/subtitles", self.room_url);
        let response = self
            .http
            .get(url)
            .timeout(SUBTITLES_TIMEOUT)
            .send()
            .await?
            .error_for_status()?;
        let fetched = Subtitles {
            format: offered.format,
            content: response.bytes().await?.into(),
        };
        let exchange = &mut lock(&self.shared).subtitles;
        exchange.fetched_version = Some(offered.version);
        // After a relay restart the partner sends the same ones again.
        if exchange.fetched.as_ref() != Some(&fetched) {
            exchange.fetched = Some(fetched);
            exchange.taken = false;
        }
        Ok(())
    }

    async fn post(&self, action: &Action) -> reqwest::Result<Option<Snapshot>> {
        let request = self
            .http
            .post(&self.room_url)
            .timeout(ACTION_TIMEOUT)
            .json(action);
        request.send().await?.error_for_status()?.json().await
    }
}
