//! The half of pairing that types the code. The other half, and why it is safe, is in
//! `rust/link/src/pair.rs`, which this has to match byte for byte.

use std::time::Duration;

use iroh::endpoint::{RecvStream, SendStream};
use iroh::{Endpoint, EndpointId, SecretKey};
use n0_future::time::timeout;
use sha2::{Digest, Sha256};

use crate::link::{Link, Partner, Reason, State};
use crate::Failure;

const PAIR: &[u8] = b"ketchi/pair/1";
/// A browser that has just opened needs a moment longer than a phone.
const FIND_FOR: Duration = Duration::from_secs(40);
const ANSWER_WITHIN: Duration = Duration::from_secs(190);

pub const PICTURES: [&str; 64] = [
    "🐶", "🐱", "🐰", "🦊", "🐻", "🐼", "🐨", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🦉", "🦄",
    "🐝", "🦋", "🐢", "🐙", "🐬", "🐳", "🐘", "🦒", "🌵", "🌲", "🍀", "🌻", "🌹", "🍄", "🌙", "⭐",
    "🔥", "🌈", "☂️", "⛄", "🍎", "🍌", "🍉", "🍓", "🍒", "🍍", "🥕", "🌽", "🍞", "🧀", "🍕", "🍩",
    "🍦", "🎂", "🍿", "☕", "⚽", "🎸", "🎈", "🎁", "🚗", "🚀", "⛵", "🚲", "🏠", "🔑", "⏰", "💡",
];

const LETTERS: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

fn hash(parts: &[&[u8]]) -> [u8; 32] {
    let mut hash = Sha256::new();
    for part in parts {
        hash.update(part);
    }
    hash.finalize().into()
}

fn pictures(host: EndpointId, guest: EndpointId, hosts: &[u8; 32], guests: &[u8; 32]) -> String {
    let hash = hash(&[
        b"ketchi pictures",
        host.as_bytes(),
        guest.as_bytes(),
        hosts,
        guests,
    ]);
    hash[..3]
        .iter()
        .map(|byte| PICTURES[(byte % 64) as usize])
        .collect::<Vec<_>>()
        .join(" ")
}

async fn read<const N: usize>(from: &mut RecvStream) -> Result<[u8; N], Failure> {
    let mut content = [0; N];
    from.read_exact(&mut content).await?;
    Ok(content)
}

pub(crate) async fn join(link: &Link, device: &Endpoint, code: &str) -> Result<Partner, Reason> {
    link.show(Some(State::Looking));
    let place = hash(&[b"ketchi pairing code ", code.as_bytes()]);
    let place = SecretKey::from_bytes(&place).public();
    let Ok(Ok(meeting)) = timeout(FIND_FOR, device.connect(place, PAIR)).await else {
        return Err(Reason::NotFound);
    };
    let ask = async {
        let (mut to, mut from) = meeting.open_bi().await?;
        let ours = SecretKey::generate().to_bytes();
        to.write_all(&hash(&[&ours])).await?;
        let host = EndpointId::from_bytes(&read(&mut from).await?)?;
        let theirs: [u8; 32] = read(&mut from).await?;
        to.write_all(&ours).await?;
        let pictures = pictures(host, device.id(), &theirs, &ours);
        Ok::<(SendStream, RecvStream, EndpointId, String), Failure>((to, from, host, pictures))
    };
    let Ok(Ok((mut to, mut from, host, pictures))) = timeout(Duration::from_secs(15), ask).await
    else {
        return Err(Reason::Lost);
    };
    link.show(Some(State::AwaitingYes { pictures }));
    let answer = async {
        let [yes] = read(&mut from).await?;
        if yes == 0 {
            return Ok(None);
        }
        let room = String::from_utf8(read::<8>(&mut from).await?.to_vec())?;
        if !room.bytes().all(|letter| LETTERS.contains(&letter)) {
            return Err("not a room".into());
        }
        to.write_all(&[1]).await?;
        to.finish()?;
        let _ = timeout(Duration::from_secs(5), to.stopped()).await;
        Ok::<_, Failure>(Some(room))
    };
    match timeout(ANSWER_WITHIN, answer).await {
        Ok(Ok(Some(room))) => Ok(Partner { id: host, room }),
        Ok(Ok(None)) => Err(Reason::Refused),
        _ => Err(Reason::Lost),
    }
}

#[cfg(test)]
mod tests {
    /// The two lists must stay the same, or the pictures would differ between a phone and a browser.
    #[test]
    fn the_pictures_and_letters_are_the_phones() {
        let phone = include_str!("../../../rust/link/src/pair.rs");
        for picture in super::PICTURES {
            assert!(phone.contains(&format!("\"{picture}\"")));
        }
        let list = |text: &str| {
            let from = text.find("; 64] = [").unwrap();
            text[from..].split("];").next().unwrap().to_owned()
        };
        assert_eq!(list(phone), list(include_str!("pair.rs")));
        assert!(phone.contains(std::str::from_utf8(super::LETTERS).unwrap()));
    }
}
