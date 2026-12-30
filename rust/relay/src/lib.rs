//! Relays play, pause and seek between two phones. It never sees the video.
//! Phones long-poll for a snapshot of their room and POST actions to change it.

// The same clock that the players use.
#[path = "../../client/src/clock.rs"]
mod clock;
mod invite;
mod mail;
mod plans;
mod signals;
mod stream;

use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Bytes;
use axum::extract::{DefaultBodyLimit, Path, Query, State};
use axum::http::StatusCode;
use axum::routing::{get, post};
use axum::{Json, Router};
use ketchi_core::{
    Action, Pinned, Said, Snapshot, SubtitleFormat, SubtitlesInfo, Time, MAX_SAID,
    MAX_SUBTITLE_BYTES, MOVIE_PIECE, SAME_LENGTH_MS,
};
use serde::Deserialize;
use tokio::sync::watch;

pub use plans::Plans;

const MAX_ROOMS: usize = 10_000;
/// Across all rooms, so that uploads can't use up the relay's memory.
const MAX_ALL_SUBTITLE_BYTES: usize = 100 * 1024 * 1024;

struct Subtitles {
    from: String,
    info: SubtitlesInfo,
    content: Bytes,
}

struct Member {
    duration: Option<i64>,
    asks: bool,
    offers: Option<u64>,
    said: Option<Said>,
    joined: i64,
    inbox: signals::Inbox,
    polls: usize,
    /// Goes up on every contact, so an old "has this phone gone?" timer knows to do nothing.
    contact: u64,
}

struct Room {
    seq: watch::Sender<i64>,
    playing: bool,
    position: Option<i64>,
    /// How long the movie is that `position` belongs to.
    movie: Option<i64>,
    at: i64,
    members: HashMap<String, Member>,
    /// The latest anyone shared. Forgotten with the room.
    subtitles: Option<Subtitles>,
    /// Who pinned a message, and its words. It stays while its writer is away.
    pinned: Option<(String, String)>,
    stream: stream::Stream,
}

impl Room {
    fn new() -> Self {
        Room {
            // Seeding seq with the clock keeps it increasing across relay restarts.
            seq: watch::Sender::new(steady_now()),
            playing: false,
            position: None,
            movie: None,
            at: steady_now(),
            members: HashMap::new(),
            subtitles: None,
            pinned: None,
            stream: Default::default(),
        }
    }

    fn set(&mut self, playing: bool, position: i64) {
        self.playing = playing;
        self.position = Some(position);
        self.at = steady_now();
    }

    /// Someone has opened a movie. The first one decides where to begin; after that the room
    /// keeps the place, unless this is another movie than the last one.
    fn open(&mut self, id: &str, duration: i64, position: i64) {
        let differs = |other: i64| (other - duration).abs() > SAME_LENGTH_MS;
        let partner = self.partner_of(id).and_then(|partner| partner.duration);
        if let (Some(movie), Some(at)) = (self.movie, self.position) {
            let finished = at >= movie - SAME_LENGTH_MS;
            // Two copies of different lengths are fine, as long as they are watching.
            let partner_stays =
                partner.is_some_and(|theirs| (theirs - movie).abs() <= SAME_LENGTH_MS);
            if differs(movie) && !self.playing && (finished || !partner_stays) {
                self.position = None;
                self.subtitles = self.subtitles.take().filter(|s| s.from == id);
            }
        }
        if self.position.is_none() {
            self.movie = Some(duration);
            self.set(false, position);
        }
    }

    fn changed(&self) {
        self.seq.send_modify(|seq| *seq += 1);
    }

    fn partner_of(&self, id: &str) -> Option<&Member> {
        let partner = self.members.iter().find(|(key, _)| *key != id);
        partner.map(|(_, member)| member)
    }

    fn snapshot(&self, id: &str) -> Snapshot {
        let me = self.members.get(id);
        let partner = self.partner_of(id);
        Snapshot {
            seq: *self.seq.borrow(),
            playing: self.playing,
            position: self.position,
            at: self.at,
            ready: me.is_some_and(|m| m.duration.is_some()),
            partner_here: partner.is_some(),
            partner_duration: partner.and_then(|m| m.duration),
            subtitles: self
                .subtitles
                .as_ref()
                .filter(|s| s.from != id)
                .map(|s| s.info),
            asks: me.is_some_and(|m| m.asks),
            partner_asks: partner.is_some_and(|m| m.asks),
            offers: me.and_then(|m| m.offers),
            partner_offers: partner.and_then(|m| m.offers),
            // Not what was said before this phone came.
            partner_said: partner
                .and_then(|m| m.said.clone())
                .filter(|said| me.is_some_and(|m| said.id > m.joined)),
            pinned: self.pinned.as_ref().map(|(from, text)| Pinned {
                text: text.clone(),
                mine: from == id,
            }),
            partner_joined: partner.map_or(0, |m| m.joined),
        }
    }

    fn remove(&mut self, id: &str) {
        if self.members.remove(id).is_none() {
            return;
        }
        if let (true, Some(position)) = (self.playing, self.position) {
            self.set(false, position + steady_now() - self.at);
        }
        self.changed();
    }
}

struct Relay {
    rooms: Mutex<HashMap<String, Room>>,
    poll_for: Duration,
    grace: Duration,
}

type Failure = (StatusCode, &'static str);

impl Relay {
    fn rooms(&self) -> MutexGuard<'_, HashMap<String, Room>> {
        self.rooms.lock().unwrap()
    }

    fn leave(&self, code: &str, id: &str) {
        let mut rooms = self.rooms();
        if let Some(room) = rooms.get_mut(code) {
            room.remove(id);
            if room.members.is_empty() {
                rooms.remove(code);
            }
        }
    }

    /// A phone that stays silent for the grace period has left, and the movie pauses.
    fn leave_if_silent(self: &Arc<Self>, code: String, id: String, contact: u64) {
        let relay = self.clone();
        tokio::spawn(async move {
            tokio::time::sleep(relay.grace).await;
            let silent = relay
                .rooms()
                .get(&code)
                .and_then(|room| room.members.get(&id))
                .is_some_and(|m| m.polls == 0 && m.contact == contact);
            if silent {
                relay.leave(&code, &id);
            }
        });
    }
}

fn valid_code(code: &str) -> bool {
    let allowed = |b: u8| b.is_ascii_uppercase() || b.is_ascii_digit();
    code.len() == 8 && code.bytes().all(allowed)
}

fn check_address(code: &str, id: &str) -> Result<(), Failure> {
    let valid_id = id.len() == 36 && id.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-');
    if valid_code(code) && valid_id {
        Ok(())
    } else {
        Err((StatusCode::NOT_FOUND, "not found"))
    }
}

/// Finds or creates the room and adds the phone if there's space.
fn join<'a>(
    rooms: &'a mut HashMap<String, Room>,
    code: &str,
    id: &str,
) -> Result<&'a mut Room, Failure> {
    check_address(code, id)?;
    if !rooms.contains_key(code) && rooms.len() >= MAX_ROOMS {
        return Err((StatusCode::SERVICE_UNAVAILABLE, "relay full"));
    }
    let room = rooms.entry(code.to_owned()).or_insert_with(Room::new);
    if !room.members.contains_key(id) {
        if room.members.len() >= 2 {
            return Err((StatusCode::CONFLICT, "room full"));
        }
        let joined = *room.seq.borrow();
        room.members.insert(
            id.to_owned(),
            Member {
                duration: None,
                asks: false,
                offers: None,
                said: None,
                joined,
                inbox: Default::default(),
                polls: 0,
                contact: 0,
            },
        );
        room.changed();
    }
    Ok(room)
}

/// Marks a phone as connected for as long as its request is open, however that request ends.
struct Contact {
    relay: Arc<Relay>,
    code: String,
    id: String,
}

impl Contact {
    fn start(relay: &Arc<Relay>, member: &mut Member, code: &str, id: &str) -> Self {
        member.polls += 1;
        Contact {
            relay: relay.clone(),
            code: code.to_owned(),
            id: id.to_owned(),
        }
    }
}

impl Drop for Contact {
    fn drop(&mut self) {
        let contact = {
            let mut rooms = self.relay.rooms();
            let Some(member) = rooms
                .get_mut(&self.code)
                .and_then(|r| r.members.get_mut(&self.id))
            else {
                return;
            };
            member.polls = member.polls.saturating_sub(1);
            member.contact += 1;
            member.contact
        };
        self.relay
            .leave_if_silent(self.code.clone(), self.id.clone(), contact);
    }
}

#[derive(Deserialize)]
struct Since {
    #[serde(default)]
    since: i64,
}

async fn poll(
    State(relay): State<Arc<Relay>>,
    Path((code, id)): Path<(String, String)>,
    Query(Since { since }): Query<Since>,
) -> Result<Json<Snapshot>, Failure> {
    let (_contact, mut seq) = {
        let mut rooms = relay.rooms();
        let room = join(&mut rooms, &code, &id)?;
        let seq = room.seq.subscribe();
        let member = room.members.get_mut(&id).expect("just joined");
        (Contact::start(&relay, member, &code, &id), seq)
    };
    // Ends early on a change, or if the room closes.
    let _ = tokio::time::timeout(relay.poll_for, seq.wait_for(|seq| *seq != since)).await;

    let rooms = relay.rooms();
    let room = rooms.get(&code).ok_or((StatusCode::GONE, "left"))?;
    Ok(Json(room.snapshot(&id)))
}

async fn act(
    State(relay): State<Arc<Relay>>,
    Path((code, id)): Path<(String, String)>,
    Json(action): Json<Action>,
) -> Result<Json<Option<Snapshot>>, Failure> {
    let valid = match &action {
        Action::Ready { duration, position } => *duration >= 0 && *position >= 0,
        Action::State { position, .. } => *position >= 0,
        Action::Say { text } | Action::Pin { text } => {
            !text.trim().is_empty() && text.chars().count() <= MAX_SAID
        }
        Action::Ask | Action::Offer { .. } | Action::Unpin | Action::Leave => true,
    };
    if !valid {
        return Err((StatusCode::BAD_REQUEST, "not allowed"));
    }
    if let Action::Leave = action {
        relay.leave(&code, &id);
        return Ok(Json(None));
    }
    let _contact;
    let mut rooms = relay.rooms();
    let room = join(&mut rooms, &code, &id)?;
    let next = *room.seq.borrow() + 1;
    let partner_offers = room.partner_of(&id).and_then(|partner| partner.offers);
    let member = room.members.get_mut(&id).expect("just joined");
    _contact = Contact::start(&relay, member, &code, &id);
    match action {
        Action::Ready { duration, position } => {
            member.duration = Some(duration);
            if partner_offers.is_none() {
                member.asks = false; // left over from before: it has the movie after all
            }
            room.open(&id, duration, position);
        }
        Action::State { playing, position } => {
            let both_ready =
                room.members.len() == 2 && room.members.values().all(|m| m.duration.is_some());
            room.set(playing && both_ready, position);
        }
        Action::Ask => member.asks = true,
        Action::Offer { size } => member.offers = Some(size),
        Action::Say { text } => member.said = Some(Said { id: next, text }),
        Action::Pin { text } => room.pinned = Some((id.clone(), text)),
        Action::Unpin => room.pinned = None,
        Action::Leave => unreachable!("handled above"),
    }
    room.changed();
    let snapshot = room.snapshot(&id);
    drop(rooms); // before `_contact`, which locks the rooms again
    Ok(Json(Some(snapshot)))
}

async fn share_subtitles(
    State(relay): State<Arc<Relay>>,
    Path((code, id, format)): Path<(String, String, SubtitleFormat)>,
    content: Bytes,
) -> Result<(), Failure> {
    let _contact;
    let mut rooms = relay.rooms();
    let stored: usize = rooms
        .values()
        .filter_map(|r| r.subtitles.as_ref())
        .map(|s| s.content.len())
        .sum();
    if stored + content.len() > MAX_ALL_SUBTITLE_BYTES {
        return Err((StatusCode::SERVICE_UNAVAILABLE, "relay full"));
    }
    let room = join(&mut rooms, &code, &id)?;
    let member = room.members.get_mut(&id).expect("just joined");
    _contact = Contact::start(&relay, member, &code, &id);
    let version = *room.seq.borrow() + 1;
    room.subtitles = Some(Subtitles {
        from: id,
        info: SubtitlesInfo { version, format },
        content,
    });
    room.changed();
    drop(rooms); // before `_contact`, which locks the rooms again
    Ok(())
}

async fn fetch_subtitles(
    State(relay): State<Arc<Relay>>,
    Path((code, id)): Path<(String, String)>,
) -> Result<Bytes, Failure> {
    let rooms = relay.rooms();
    let room = rooms
        .get(&code)
        .filter(|room| room.members.contains_key(&id));
    let subtitles = room.and_then(|room| room.subtitles.as_ref());
    subtitles
        .map(|s| s.content.clone())
        .ok_or((StatusCode::NOT_FOUND, "not found"))
}

/// The time that everyone in a room goes by. It starts with the time of day but never jumps, as that does when a phone finds
/// its network again: whoever had measured this clock before would then be behind or ahead.
fn steady_now() -> i64 {
    static START: OnceLock<i64> = OnceLock::new();
    START.get_or_init(|| now() - clock::now()) + clock::now()
}

fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}

pub fn app(poll_for: Duration, grace: Duration, plans: Arc<Plans>) -> Router {
    let relay = Relay {
        rooms: Mutex::default(),
        poll_for,
        grace,
    };
    Router::new()
        .route("/time", get(|| async { Json(Time { now: steady_now() }) }))
        .route("/join/{code}", get(invite::page))
        .route("/rooms/{code}/{id}", get(poll).post(act))
        .route("/ice", get(|| async { Json(signals::ice_servers()) }))
        .route("/rooms/{code}/{id}/signals/{after}", get(signals::receive))
        .route("/rooms/{code}/{id}/subtitles", get(fetch_subtitles))
        .layer(DefaultBodyLimit::max(1024))
        .route(
            "/rooms/{code}/{id}/subtitles/{format}",
            post(share_subtitles).layer(DefaultBodyLimit::max(MAX_SUBTITLE_BYTES)),
        )
        .route("/rooms/{code}/{id}/movie/{from}", get(stream::fetch))
        .route(
            "/rooms/{code}/{id}/signals",
            post(signals::send).layer(DefaultBodyLimit::max(signals::MAX_SIGNAL_BYTES)),
        )
        .route("/rooms/{code}/{id}/wanted", get(stream::wanted))
        .route(
            "/rooms/{code}/{id}/pieces/{piece}",
            post(stream::send).layer(DefaultBodyLimit::max(MOVIE_PIECE)),
        )
        .with_state(Arc::new(relay))
        .merge(
            Router::new()
                .route("/plans/{code}/{id}", post(plans::update))
                .layer(DefaultBodyLimit::max(2048))
                .with_state(plans),
        )
        .merge(
            Router::new()
                .route("/mail/{code}/{id}", post(mail::send))
                .route("/mail/{code}/{id}/{after}", get(mail::receive))
                .layer(DefaultBodyLimit::max(mail::MAX_LETTER_BYTES))
                .with_state(Arc::new(mail::Mail::new(poll_for))),
        )
}
