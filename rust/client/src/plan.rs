//! Getting ready for a movie date: is it the same movie, and does the partner have it yet?

use std::io::{self, Read, Seek, SeekFrom};
use std::time::Duration;

use ketchi_core::{Plan, PlanUpdate};
use reqwest::StatusCode;
use sha2::{Digest, Sha256};

const PART: u64 = 256 * 1024;
const PARTS: u64 = 64;

/// Identifies a file by its contents, whatever its name. Exact copies always agree.
///
/// Reading a whole movie takes a phone up to a minute, so this reads its size and 64 parts spread
/// evenly from start to end. An unfinished download has a different size or is missing some parts.
pub fn fingerprint(mut file: impl Read + Seek) -> io::Result<String> {
    let size = file.seek(SeekFrom::End(0))?;
    let mut hash = Sha256::new();
    hash.update(size.to_le_bytes());
    let last = size.saturating_sub(PART);
    let mut part = Vec::with_capacity(PART as usize);
    for n in 0..PARTS {
        file.seek(SeekFrom::Start(
            (last as u128 * n as u128 / (PARTS - 1) as u128) as u64,
        ))?;
        part.clear();
        file.by_ref().take(PART).read_to_end(&mut part)?;
        hash.update(&part);
    }
    Ok(hash
        .finalize()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect())
}

#[derive(Debug, PartialEq)]
pub enum PlanError {
    Offline,
    /// Two other people are already using this party code.
    Full,
}

/// Tells the relay how far we are and returns how far the partner is. Waits for the network, so
/// don't call it from the main thread.
pub fn update_plan(
    relay_url: &str,
    code: &str,
    client_id: &str,
    update: &PlanUpdate,
) -> Result<Plan, PlanError> {
    let request = async {
        reqwest::Client::new()
            .post(format!("{relay_url}/plans/{code}/{client_id}"))
            .json(update)
            .timeout(Duration::from_secs(10))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await
    };
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .expect("could not start the network")
        .block_on(request)
        .map_err(|error: reqwest::Error| match error.status() {
            Some(StatusCode::CONFLICT) => PlanError::Full,
            _ => PlanError::Offline,
        })
}

#[cfg(test)]
mod tests {
    use super::fingerprint;
    use std::io::Cursor;

    #[test]
    fn only_exact_copies_share_a_fingerprint() {
        let movie: Vec<u8> = (0..40_000_000u32).map(|n| (n ^ (n >> 9)) as u8).collect();
        let of = |bytes: &[u8]| fingerprint(Cursor::new(bytes)).unwrap();
        assert_eq!(of(&movie), of(&movie.clone()));
        assert_ne!(of(&movie), of(&movie[..movie.len() - 1]));

        // Downloads that reserve the full size first and stop halfway.
        let mut unfinished = movie.clone();
        unfinished[20_000_000..].fill(0);
        assert_ne!(of(&movie), of(&unfinished));
        assert_eq!(of(b"tiny"), of(b"tiny"));
        assert_ne!(of(b""), of(b"tiny"));
    }
}
