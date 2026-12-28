//! Letters from one phone to the other, whether or not they are watching something. They are only on
//! their way here: whoever wrote one keeps it until the partner's phone has confirmed it.

use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::Json;
use ketchi_core::Signal;
use tokio::sync::Notify;

use crate::{check_address, now, Failure};

/// Enough for half a minute of speech.
pub const MAX_LETTER_BYTES: usize = 512 * 1024;
const MOST_LETTERS: usize = 100;
const MOST_ROOMS: usize = 1_000;

#[derive(Default)]
struct Shelf {
    last: i64,
    /// Who wrote it, and the letter.
    letters: VecDeque<(String, Signal)>,
    arrived: Arc<Notify>,
}

pub struct Mail {
    shelves: Mutex<HashMap<String, Shelf>>,
    poll_for: Duration,
}

impl Mail {
    pub fn new(poll_for: Duration) -> Mail {
        Mail {
            shelves: Mutex::default(),
            poll_for,
        }
    }

    fn lock(&self) -> MutexGuard<'_, HashMap<String, Shelf>> {
        self.shelves.lock().unwrap()
    }
}

pub async fn send(
    State(mail): State<Arc<Mail>>,
    Path((code, id)): Path<(String, String)>,
    text: String,
) -> Result<(), Failure> {
    check_address(&code, &id)?;
    let mut shelves = mail.lock();
    if !shelves.contains_key(&code) && shelves.len() >= MOST_ROOMS {
        return Err((StatusCode::TOO_MANY_REQUESTS, "too many rooms"));
    }
    let shelf = shelves.entry(code).or_default();
    if shelf.letters.len() >= MOST_LETTERS {
        shelf.letters.pop_front(); // it will be sent again
    }
    shelf.last = now().max(shelf.last + 1);
    let letter = Signal {
        id: shelf.last,
        text,
    };
    shelf.letters.push_back((id, letter));
    shelf.arrived.notify_waiters();
    Ok(())
}

/// The partner's letters newer than `after`. Older ones have arrived and can go.
pub async fn receive(
    State(mail): State<Arc<Mail>>,
    Path((code, id, after)): Path<(String, String, i64)>,
) -> Result<Json<Vec<Signal>>, Failure> {
    check_address(&code, &id)?;
    let arrived = mail.lock().entry(code.clone()).or_default().arrived.clone();
    let until = tokio::time::Instant::now() + mail.poll_for;
    loop {
        let more = arrived.notified();
        let found: Vec<Signal> = {
            let mut shelves = mail.lock();
            let shelf = shelves.entry(code.clone()).or_default();
            shelf
                .letters
                .retain(|(from, letter)| *from == id || letter.id > after);
            let theirs = shelf.letters.iter().filter(|(from, _)| *from != id);
            theirs.map(|(_, letter)| letter.clone()).collect()
        };
        if !found.is_empty() || tokio::time::timeout_at(until, more).await.is_err() {
            return Ok(Json(found));
        }
    }
}
