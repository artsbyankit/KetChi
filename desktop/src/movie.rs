//! Reading movies: ours for the partner, and the partner's for our player.

use std::fs::File;
use std::io;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use ketchi_client::{MovieReader, ReadMovie};

#[cfg(unix)]
fn read_at(file: &File, content: &mut [u8], at: u64) -> io::Result<usize> {
    std::os::unix::fs::FileExt::read_at(file, content, at)
}

#[cfg(windows)]
fn read_at(file: &File, content: &mut [u8], at: u64) -> io::Result<usize> {
    std::os::windows::fs::FileExt::seek_read(file, content, at)
}

/// Our movie as the partner may stream it, and its size.
pub fn to_offer(path: &Path) -> io::Result<(u64, ReadMovie)> {
    let file = File::open(path)?;
    let size = file.metadata()?.len();
    let read = move |from: u64, length: usize| {
        let mut content = vec![0; length];
        let mut filled = 0;
        while filled < length {
            match read_at(&file, &mut content[filled..], from + filled as u64) {
                Ok(0) => break,
                Ok(count) => filled += count,
                Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
                Err(error) => return Err(error),
            }
        }
        content.truncate(filled);
        Ok(content)
    };
    Ok((size, Arc::new(read)))
}

/// The movie on the partner's phone. Nothing of it is kept here.
pub struct PartnerMovie {
    pub size: u64,
    reader: Mutex<MovieReader>,
    closed: AtomicBool,
}

impl PartnerMovie {
    pub fn new(size: u64, reader: MovieReader) -> Arc<PartnerMovie> {
        Arc::new(PartnerMovie { size, reader: Mutex::new(reader), closed: AtomicBool::new(false) })
    }

    /// Whoever is waiting for a piece stops waiting.
    pub fn close(&self) {
        self.closed.store(true, Ordering::Relaxed);
    }
}

/// One place in it from which the player reads on.
pub struct Reading {
    movie: Arc<PartnerMovie>,
    at: u64,
    part: Vec<u8>,
    /// Where `part` begins in the movie.
    part_at: u64,
}

impl Reading {
    pub fn new(movie: Arc<PartnerMovie>) -> Reading {
        Reading { movie, at: 0, part: Vec::new(), part_at: 0 }
    }

    pub fn size(&self) -> u64 {
        self.movie.size
    }

    pub fn seek(&mut self, to: u64) {
        self.at = to;
    }

    /// Waits as long as it takes. `None` means that it was cancelled, and 0 that the movie is over.
    pub fn read(&mut self, into: &mut [u8], cancelled: &AtomicBool) -> Option<usize> {
        if self.at >= self.movie.size || into.is_empty() {
            return Some(0);
        }
        while !(self.part_at..self.part_at + self.part.len() as u64).contains(&self.at) {
            if cancelled.load(Ordering::Relaxed) || self.movie.closed.load(Ordering::Relaxed) {
                return None;
            }
            let part = self.movie.reader.lock().unwrap().read(self.at, Duration::from_millis(100));
            match part {
                Some(part) if !part.is_empty() => {
                    self.part = part;
                    self.part_at = self.at;
                }
                // It answers at once if the party is over, or if there is less than they promised.
                _ => std::thread::sleep(Duration::from_millis(20)),
            }
        }
        let left = &self.part[(self.at - self.part_at) as usize..];
        let count = left.len().min(into.len());
        into[..count].copy_from_slice(&left[..count]);
        self.at += count as u64;
        Some(count)
    }
}
