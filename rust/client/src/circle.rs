//! One movie for more than two. Whoever has the movie holds a room of its own with every guest, exactly like the
//! room of two, so the guests need no link among themselves and never learn how to reach each other.
//!
//! The rules, in one place:
//! * The host's player is the truth. Every room is kept where it is.
//! * A guest may pause, resume and jump, for everybody. If several act at once, the last one to reach the host decides,
//!   and all rooms end up the same.
//! * Everybody waits for the host, as the movie comes from there. Nobody waits for a guest: one that loads, drops out or
//!   comes late lands where the others are by then.

use std::sync::Arc;

use ketchi_core::{target_position, Snapshot};
use serde_json::Value;

use crate::{clock, lock, Party, ReadMovie, Subtitles};

/// Each of them gets the whole movie from the host's internet connection.
pub const MOST_GUESTS: usize = 3;
/// What a viewer does moves the movie by more than this. Anything less is only drift.
const JUMP_MS: i64 = 1_000;
const DRIFT_PLAYING_MS: i64 = 250;
const DRIFT_PAUSED_MS: i64 = 40;
const ALIGN_AGAIN_MS: i64 = 5_000;
/// A shorter stop of the host's player isn't worth a pause for everybody.
const HOST_LOADS_MS: i64 = 1_500;
/// How long the host's player may take to do what a guest wanted, before it counts as the host's own wish.
const OBEYS_WITHIN_MS: i64 = 1_500;
/// What guests say to each other. Everything else is between a guest and the host.
const PASSED_ON: [&str; 2] = ["react", "chat"];

/// What a guest did, for the host's player.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Order {
    pub playing: bool,
    pub position: i64,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Presence {
    Away,
    /// In the room, but the movie isn't open yet.
    Opening,
    Here,
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct Place {
    playing: bool,
    position: i64,
    at: i64,
}

impl Place {
    fn now(&self, now: i64, duration: i64) -> i64 {
        target_position(self.playing, self.position, self.at, now, duration)
    }
}

struct Seat {
    id: i64,
    name: String,
    address: (String, String),
    party: Party,
    presence: Presence,
    /// How often this guest had been gone when we last told them where the movie is.
    absences: u32,
    /// The state of the room that we have dealt with, on the room's own clock.
    known: Option<Place>,
    told_at: i64,
    offered: bool,
}

impl Seat {
    fn tell(&mut self, truth: Place, now: i64, duration: i64) {
        self.party.viewer_acted(truth.playing, truth.now(now, duration));
        self.told_at = now;
    }
}

pub struct Circle {
    client_id: String,
    seats: Vec<Seat>,
    duration: Option<i64>,
    movie: Option<(u64, ReadMovie)>,
    subtitles: Option<Subtitles>,
    truth: Option<Place>,
    loads_since: Option<i64>,
    obeys_until: i64,
}

impl Circle {
    pub fn new(client_id: &str) -> Circle {
        Circle {
            client_id: client_id.to_owned(),
            seats: Vec::new(),
            duration: None,
            movie: None,
            subtitles: None,
            truth: None,
            loads_since: None,
            obeys_until: 0,
        }
    }

    /// Opens a room for a guest. Doing it again changes nothing, unless their link has moved. `false` if all seats are taken.
    pub fn seat(&mut self, id: i64, name: &str, relay_url: &str, code: &str) -> bool {
        let address = (relay_url.to_owned(), code.to_owned());
        if let Some(seat) = self.seats.iter_mut().find(|seat| seat.id == id) {
            if seat.address == address {
                seat.name = name.to_owned();
                return true;
            }
            self.unseat(id);
        }
        if self.seats.len() >= MOST_GUESTS {
            return false;
        }
        let party = Party::join(relay_url, code, &self.client_id);
        if let Some(duration) = self.duration {
            party.opened(duration, self.truth.map_or(0, |truth| truth.now(clock::now(), duration)));
        }
        if let Some(subtitles) = &self.subtitles {
            party.share_subtitles(subtitles.clone());
        }
        self.seats.push(Seat {
            id,
            name: name.to_owned(),
            address,
            party,
            presence: Presence::Away,
            absences: 0,
            known: None,
            told_at: 0,
            offered: false,
        });
        true
    }

    pub fn unseat(&mut self, id: i64) {
        if let Some(at) = self.seats.iter().position(|seat| seat.id == id) {
            self.seats.remove(at).party.leave();
        }
    }

    pub fn guests(&self) -> impl Iterator<Item = (i64, Presence)> + '_ {
        self.seats.iter().map(|seat| (seat.id, seat.presence))
    }

    /// The host's player has opened the movie.
    pub fn opened(&mut self, duration: i64, position: i64) {
        self.duration = Some(duration);
        for seat in &self.seats {
            seat.party.opened(duration, position);
        }
    }

    /// Guests who don't have the movie may stream this one. They read it at their own pace.
    pub fn offer(&mut self, size: u64, read: ReadMovie) {
        self.movie = Some((size, read));
        for seat in &mut self.seats {
            seat.offered = false;
        }
    }

    pub fn share_subtitles(&mut self, subtitles: Subtitles) {
        for seat in &self.seats {
            seat.party.share_subtitles(subtitles.clone());
        }
        self.subtitles = Some(subtitles);
    }

    /// About ten times a second, with what the host's player is doing. Whatever changed there, the guests' rooms follow.
    /// Returns what the player should do if a guest changed something.
    pub fn tick(&mut self, playing: bool, position: i64, buffering: bool) -> Option<Order> {
        self.answer_asks();
        let duration = self.duration?;
        let now = clock::now();

        self.loads_since = (buffering && playing).then(|| self.loads_since.unwrap_or(now));
        let loads = self.loads_since.is_some_and(|since| now - since >= HOST_LOADS_MS);
        let host = Place { playing: playing && !loads, position, at: now };
        let changed = self.truth.is_none_or(|truth| {
            // Up to that moment, a player that has stopped to load is only a little late.
            let jumped = (truth.now(now, duration) - position).abs() > JUMP_MS;
            truth.playing != host.playing || jumped && self.loads_since.is_none()
        });
        let obeying = now < self.obeys_until;
        if !changed {
            self.obeys_until = 0;
        }
        if !changed || !obeying {
            if self.loads_since.is_none() || changed {
                self.truth = Some(host);
            }
            if changed {
                self.tell_all(None, now, duration);
            }
        }

        let mut order = None;
        for at in 0..self.seats.len() {
            let truth = self.truth?;
            if let Some(theirs) = self.look(at, truth, now, duration) {
                self.truth = Some(theirs);
                self.obeys_until = now + OBEYS_WITHIN_MS;
                self.tell_all(Some(at), now, duration);
                order = Some(Order {
                    // While the host loads, every room is paused, which nobody has asked for.
                    playing: theirs.playing || loads && playing,
                    position: theirs.position,
                });
            }
        }
        order
    }

    /// Looks into one room. Returns where its guest has moved the movie, if they did.
    fn look(&mut self, at: usize, truth: Place, now: i64, duration: i64) -> Option<Place> {
        let seat = &mut self.seats[at];
        seat.party.tick(truth.now(now, duration), false); // for when the room has to be told again
        let (room, unconfirmed, absences, offset, sent) = {
            let shared = lock(&seat.party.shared);
            let room = shared.latest.clone().filter(|_| shared.connected);
            (room, shared.unconfirmed, shared.absences, shared.clock_offset, shared.sent)
        };
        let Some((room, position)) = room.filter(is_here).and_then(|room| {
            let position = room.position?;
            Some((room, position))
        }) else {
            let shared = lock(&seat.party.shared);
            let opening = shared.connected && shared.latest.as_ref().is_some_and(|room| room.partner_here);
            drop(shared);
            seat.presence = if opening { Presence::Opening } else { Presence::Away };
            return None;
        };
        if seat.presence != Presence::Here || seat.absences != absences {
            // They come to where the others are, whatever their room says.
            seat.presence = Presence::Here;
            seat.absences = absences;
            seat.known = None;
            seat.tell(truth, now, duration);
            return None;
        }
        if unconfirmed > 0 {
            return None;
        }
        let place = Place { playing: room.playing, position, at: room.at - offset };
        let gap = (place.now(now, duration) - truth.now(now, duration)).abs();
        let state = Place { at: room.at, ..place };
        let is_new = seat.known.replace(state) != Some(state);
        // What we have told the room ourselves is never a guest's wish, however late it arrived there.
        if is_new && sent != Some((place.playing, place.position)) && (place.playing != truth.playing || gap > JUMP_MS) {
            return Some(Place { position: place.now(now, duration), at: now, ..place });
        }
        let drift = if truth.playing { DRIFT_PLAYING_MS } else { DRIFT_PAUSED_MS };
        if (gap > drift || place.playing != truth.playing) && now - seat.told_at > ALIGN_AGAIN_MS {
            seat.tell(truth, now, duration);
        }
        None
    }

    fn tell_all(&mut self, except: Option<usize>, now: i64, duration: i64) {
        let Some(truth) = self.truth else { return };
        for (at, seat) in self.seats.iter_mut().enumerate() {
            if Some(at) != except && seat.presence == Presence::Here {
                seat.tell(truth, now, duration);
            }
        }
    }

    fn answer_asks(&mut self) {
        let Some((size, read)) = &self.movie else { return };
        for seat in &mut self.seats {
            let asks = lock(&seat.party.shared).latest.as_ref().is_some_and(|room| room.partner_asks);
            if asks && !seat.offered {
                seat.party.offer_movie(*size, Arc::clone(read));
            }
            seat.offered = asks;
        }
    }

    /// To every guest who is here.
    pub fn send_signal(&self, text: &str) {
        self.pass_on(None, text);
    }

    fn pass_on(&self, except: Option<i64>, text: &str) {
        for seat in &self.seats {
            if Some(seat.id) != except && seat.presence != Presence::Away {
                seat.party.send_signal(text.to_owned());
            }
        }
    }

    /// To one guest.
    pub fn answer(&self, id: i64, text: &str) {
        if let Some(seat) = self.seats.iter().find(|seat| seat.id == id) {
            seat.party.send_signal(text.to_owned());
        }
    }

    /// What the guests have sent, and from whom. The others have got their feelings and messages by then.
    pub fn take_signals(&self) -> Vec<(i64, String)> {
        let mut taken = Vec::new();
        for seat in &self.seats {
            for text in seat.party.take_signals() {
                let Ok(Value::Object(mut message)) = serde_json::from_str(&text) else {
                    continue;
                };
                // The host says who it was, so nobody can speak for somebody else.
                message.insert("from".into(), seat.name.clone().into());
                let passed = message.get("type").and_then(Value::as_str).is_some_and(|what| PASSED_ON.contains(&what));
                let text = Value::Object(message).to_string();
                if passed {
                    self.pass_on(Some(seat.id), &text);
                }
                taken.push((seat.id, text));
            }
        }
        taken
    }

    pub fn leave(self) {
        for seat in self.seats {
            seat.party.leave();
        }
    }
}

/// Guests always get the movie from the host. Whoever doesn't ask for it is a host too, with another evening.
fn is_here(room: &Snapshot) -> bool {
    room.partner_here && room.partner_asks && room.partner_duration.is_some() && room.ready
}
