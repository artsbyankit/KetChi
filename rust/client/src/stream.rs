//! Watching a movie that is only on the partner's phone. The original file is fetched in pieces,
//! ahead of where the viewer is, so nothing is re-encoded and short network hiccups go unnoticed.

use std::collections::BTreeMap;
use std::io;
use std::sync::mpsc::{channel, Sender};
use std::sync::Arc;
use std::time::Duration;

use ketchi_core::{WantedPiece, MOVIE_PIECE};
use tokio::sync::mpsc;
use tokio::task::{AbortHandle, JoinSet};

use crate::{Connection, POLL_TIMEOUT, RETRY_AFTER};

/// Pieces on their way at once. Far-apart phones need several to use their full speed.
const AHEAD: u64 = 8;
const KEEP_BEHIND: u64 = 8;
/// Players come back to the first and last pieces, where the file is described.
const KEEP_AT_ENDS: u64 = 2;
const PIECE_TIMEOUT: Duration = Duration::from_secs(25);

/// Reads `length` bytes from a position in the movie.
pub type ReadMovie = Arc<dyn Fn(u64, usize) -> io::Result<Vec<u8>> + Send + Sync>;
type Piece = Arc<Vec<u8>>;

pub(crate) struct Request {
    piece: u64,
    reply: Sender<Piece>,
}

/// Reads the partner's movie. Use it from the player's loading thread.
pub struct MovieReader {
    pub(crate) requests: mpsc::UnboundedSender<Request>,
}

impl MovieReader {
    /// The rest of the piece that contains byte `at`, or `None` if it hasn't arrived within `wait`.
    /// Then simply ask again.
    pub fn read(&self, at: u64, wait: Duration) -> Option<Vec<u8>> {
        let (reply, answer) = channel();
        let piece = at / MOVIE_PIECE as u64;
        self.requests.send(Request { piece, reply }).ok()?;
        let content = answer.recv_timeout(wait).ok()?;
        content
            .get((at % MOVIE_PIECE as u64) as usize..)
            .map(<[u8]>::to_vec)
    }
}

enum Slot {
    Coming(AbortHandle),
    Here(Piece),
}

impl Connection {
    pub(crate) async fn fetch_movie(&self, mut requests: mpsc::UnboundedReceiver<Request>) {
        let mut slots: BTreeMap<u64, Slot> = BTreeMap::new();
        let mut coming = JoinSet::new();
        let mut waiting: Option<Request> = None;
        // After a jump only a little is fetched, so that the piece that's needed comes soon. It
        // doubles with each piece that is read in order.
        let mut ahead = 1;
        let mut latest = 0;
        let mut offered = 0;
        loop {
            tokio::select! {
                request = requests.recv() => match request {
                    Some(request) => waiting = Some(request),
                    None => std::future::pending().await, // the party ends with the other tasks
                },
                Some(done) = coming.join_next(), if !coming.is_empty() => {
                    if let Ok((piece, content)) = done {
                        slots.insert(piece, Slot::Here(Arc::new(content)));
                    }
                }
            }
            let Some(request) = &waiting else { continue };
            let first = request.piece;
            let size = self.offered_size().unwrap_or(0);
            // They send something else now, such as a smaller copy. Nothing of the old one fits into it.
            if size != offered {
                offered = size;
                slots.clear();
                coming.abort_all();
                ahead = 1;
            }
            let pieces = size.div_ceil(MOVIE_PIECE as u64);
            if first == latest + 1 {
                ahead = (ahead * 2).min(AHEAD);
            } else if first != latest {
                ahead = 1;
            }
            latest = first;
            let end = pieces.min(first + ahead);
            slots.retain(|piece, slot| {
                if (first.saturating_sub(KEEP_BEHIND)..first + AHEAD).contains(piece) {
                    return true;
                }
                match slot {
                    Slot::Here(_) => *piece < KEEP_AT_ENDS || *piece + KEEP_AT_ENDS >= pieces,
                    Slot::Coming(task) => {
                        task.abort();
                        false
                    }
                }
            });
            for piece in first..end {
                slots.entry(piece).or_insert_with(|| {
                    let url = format!("{}/movie/{}", self.room_url, piece * MOVIE_PIECE as u64);
                    Slot::Coming(coming.spawn(fetch(self.http.clone(), url, piece)))
                });
            }
            if let Some(Slot::Here(content)) = slots.get(&first) {
                let _ = request.reply.send(content.clone());
                waiting = None;
            }
        }
    }

    /// Sends the partner the pieces they ask for, for as long as we offer the movie.
    pub(crate) async fn send_movie(&self) {
        let mut senders = JoinSet::new();
        for _ in 0..AHEAD {
            senders.spawn(send_pieces(self.clone()));
        }
        while senders.join_next().await.is_some() {}
    }
}

async fn fetch(http: reqwest::Client, url: String, piece: u64) -> (u64, Vec<u8>) {
    loop {
        let content = async {
            let reply = http.get(&url).timeout(PIECE_TIMEOUT).send().await?;
            reply.error_for_status()?.bytes().await
        };
        match content.await {
            Ok(content) => return (piece, content.to_vec()),
            Err(_) => tokio::time::sleep(RETRY_AFTER).await,
        }
    }
}

async fn send_pieces(connection: Connection) {
    loop {
        if connection.movie_to_send().is_none() {
            return;
        }
        if send_piece(&connection).await.is_err() {
            tokio::time::sleep(RETRY_AFTER).await;
        }
    }
}

async fn send_piece(connection: &Connection) -> reqwest::Result<()> {
    let reply = connection
        .http
        .get(format!("{}/wanted", connection.room_url))
        .timeout(POLL_TIMEOUT)
        .send()
        .await?
        .error_for_status()?;
    let Some(WantedPiece { id, from }) = reply.json().await? else {
        return Ok(());
    };
    // Only now, as we may offer another copy than when we began to wait for this.
    let Some(read) = connection.movie_to_send() else {
        return Ok(());
    };
    let content = tokio::task::spawn_blocking(move || read(from, MOVIE_PIECE)).await;
    // If our own file can't be read, stay silent: the partner's phone waits and asks again.
    if let Ok(Ok(content)) = content {
        connection
            .http
            .post(format!("{}/pieces/{id}", connection.room_url))
            .timeout(PIECE_TIMEOUT)
            .body(content)
            .send()
            .await?
            .error_for_status()?;
    }
    Ok(())
}
