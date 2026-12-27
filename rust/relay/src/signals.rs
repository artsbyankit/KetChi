//! Passes the messages two phones need to set up a video call. The call itself goes directly from
//! phone to phone, or through a TURN server on networks that don't allow that.

use std::collections::VecDeque;
use std::sync::Arc;

use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::Json;
use ketchi_core::{IceServer, Signal};
use tokio::sync::Notify;

use crate::{now, Failure, Relay};

pub const MAX_SIGNAL_BYTES: usize = 64 * 1024;
const MAX_WAITING: usize = 200;

/// Messages on their way to one phone.
#[derive(Default)]
pub struct Inbox {
    waiting: VecDeque<Signal>,
    last: i64,
    arrived: Arc<Notify>,
}

const NOT_FOUND: Failure = (StatusCode::NOT_FOUND, "not found");

pub async fn send(
    State(relay): State<Arc<Relay>>,
    Path((code, id)): Path<(String, String)>,
    text: String,
) -> Result<(), Failure> {
    let mut rooms = relay.rooms();
    let room = rooms.get_mut(&code).ok_or(NOT_FOUND)?;
    if !room.members.contains_key(&id) {
        return Err(NOT_FOUND);
    }
    let partner = room.members.iter_mut().find(|(key, _)| **key != id);
    let (_, partner) = partner.ok_or((StatusCode::CONFLICT, "the partner isn't here"))?;
    let inbox = &mut partner.inbox;
    if inbox.waiting.len() >= MAX_WAITING {
        return Err((StatusCode::TOO_MANY_REQUESTS, "too many messages"));
    }
    inbox.last = now().max(inbox.last + 1);
    inbox.waiting.push_back(Signal {
        id: inbox.last,
        text,
    });
    inbox.arrived.notify_one();
    Ok(())
}

/// Messages newer than `after`, which itself has arrived and can be forgotten.
pub async fn receive(
    State(relay): State<Arc<Relay>>,
    Path((code, id, after)): Path<(String, String, i64)>,
) -> Result<Json<Vec<Signal>>, Failure> {
    let look = || {
        let mut rooms = relay.rooms();
        let room = rooms.get_mut(&code).ok_or(NOT_FOUND)?;
        let inbox = &mut room.members.get_mut(&id).ok_or(NOT_FOUND)?.inbox;
        inbox.waiting.retain(|signal| signal.id > after);
        let waiting: Vec<Signal> = inbox.waiting.iter().cloned().collect();
        Ok::<_, Failure>((waiting, inbox.arrived.clone()))
    };
    let (waiting, arrived) = look()?;
    if !waiting.is_empty() {
        return Ok(Json(waiting));
    }
    let _ = tokio::time::timeout(relay.poll_for, arrived.notified()).await;
    Ok(Json(look()?.0))
}

/// STUN servers tell a phone its address on the internet. TURN servers pass a call on where a
/// direct connection is impossible; they carry all of it, so each relay's owner sets up their own.
pub fn ice_servers() -> Vec<IceServer> {
    let mut servers = vec![IceServer {
        url: "stun:stun.cloudflare.com:3478".into(),
        username: String::new(),
        password: String::new(),
    }];
    let setting = |name| std::env::var(name).unwrap_or_default();
    if let Ok(url) = std::env::var("TURN_URL") {
        servers.push(IceServer {
            url,
            username: setting("TURN_USERNAME"),
            password: setting("TURN_PASSWORD"),
        });
    }
    servers
}
