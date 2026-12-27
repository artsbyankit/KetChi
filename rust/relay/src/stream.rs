//! Passes pieces of a movie from one phone to the other. A few pieces are held in memory while they
//! pass through; nothing is kept.

use std::collections::{HashMap, VecDeque};
use std::sync::Arc;
use std::time::Duration;

use axum::body::Bytes;
use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::Json;
use ketchi_core::{WantedPiece, MOVIE_PIECE};
use tokio::sync::{oneshot, Notify};

use crate::{Failure, Relay};

/// After this the viewer's phone asks again.
const PIECE_TIMEOUT: Duration = Duration::from_secs(20);
const MAX_WAITING: usize = 32;

#[derive(Default)]
pub struct Stream {
    next: u64,
    wanted: VecDeque<WantedPiece>,
    arrived: Arc<Notify>,
    waiting: HashMap<u64, oneshot::Sender<Bytes>>,
}

impl Stream {
    fn want(&mut self, from: u64) -> Result<oneshot::Receiver<Bytes>, Failure> {
        self.waiting.retain(|_, viewer| !viewer.is_closed());
        self.wanted.retain(|p| self.waiting.contains_key(&p.id));
        if self.waiting.len() >= MAX_WAITING {
            return Err((StatusCode::TOO_MANY_REQUESTS, "too many pieces"));
        }
        let (sender, receiver) = oneshot::channel();
        self.next += 1;
        self.waiting.insert(self.next, sender);
        self.wanted.push_back(WantedPiece {
            id: self.next,
            from,
        });
        self.arrived.notify_one();
        Ok(receiver)
    }
}

const NOT_FOUND: Failure = (StatusCode::NOT_FOUND, "not found");

/// The viewer's phone asks for the piece that starts at byte `from`.
pub async fn fetch(
    State(relay): State<Arc<Relay>>,
    Path((code, id, from)): Path<(String, String, u64)>,
) -> Result<Bytes, Failure> {
    let piece = {
        let mut rooms = relay.rooms();
        let room = rooms.get_mut(&code).ok_or(NOT_FOUND)?;
        let size = room.partner_of(&id).and_then(|partner| partner.offers);
        if !room.members.contains_key(&id) || size.is_none_or(|size| from >= size) {
            return Err(NOT_FOUND);
        }
        room.stream.want(from)?
    };
    match tokio::time::timeout(PIECE_TIMEOUT, piece).await {
        Ok(Ok(piece)) => Ok(piece),
        _ => Err((StatusCode::GATEWAY_TIMEOUT, "the other phone didn't answer")),
    }
}

/// The phone with the movie asks what to send next. `None` means nothing for now: ask again.
pub async fn wanted(
    State(relay): State<Arc<Relay>>,
    Path((code, id)): Path<(String, String)>,
) -> Result<Json<Option<WantedPiece>>, Failure> {
    let next = async {
        loop {
            let arrived = {
                let mut rooms = relay.rooms();
                let room = rooms.get_mut(&code).ok_or(NOT_FOUND)?;
                if room.members.get(&id).is_none_or(|m| m.offers.is_none()) {
                    return Err(NOT_FOUND);
                }
                if let Some(piece) = room.stream.wanted.pop_front() {
                    return Ok(piece);
                }
                room.stream.arrived.clone()
            };
            arrived.notified().await;
        }
    };
    match tokio::time::timeout(relay.poll_for, next).await {
        Ok(piece) => piece.map(|piece| Json(Some(piece))),
        Err(_) => Ok(Json(None)),
    }
}

pub async fn send(
    State(relay): State<Arc<Relay>>,
    Path((code, id, piece)): Path<(String, String, u64)>,
    content: Bytes,
) -> Result<(), Failure> {
    let mut rooms = relay.rooms();
    let room = rooms.get_mut(&code).ok_or(NOT_FOUND)?;
    if room.members.get(&id).is_none_or(|m| m.offers.is_none()) || content.len() > MOVIE_PIECE {
        return Err(NOT_FOUND);
    }
    // If the viewer has moved elsewhere in the movie, nobody is waiting any more.
    if let Some(viewer) = room.stream.waiting.remove(&piece) {
        let _ = viewer.send(content);
    }
    Ok(())
}
