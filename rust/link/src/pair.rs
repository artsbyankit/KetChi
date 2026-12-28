//! Pairing: one phone shows a code, the other types it in, and the first one says yes.
//!
//! The code only leads the phones to each other. Someone who guessed or overheard it could try to
//! sit in between, so both phones also show three pictures worked out from both keys. They are
//! only the same if nobody does. Each side fixes its random part before it sees the other one's,
//! so the pictures can't be tried out in advance.

use std::time::Duration;

use iroh::endpoint::{presets, RecvStream, SendStream};
use iroh::{Endpoint, EndpointId, SecretKey};
use sha2::{Digest, Sha256};
use tokio::sync::{mpsc, Notify};

use crate::{Failure, Partner, Reason, Shared, State};

const PAIR: &[u8] = b"ketchi/pair/1";
const FIND_FOR: Duration = Duration::from_secs(30);
/// How long the other person may take to look at the pictures and answer.
const ANSWER_WITHIN: Duration = Duration::from_secs(180);

/// Easy to tell apart and to name on the phone. There are 64, so each stands for 6 bits.
pub const PICTURES: [&str; 64] = [
    "🐶", "🐱", "🐰", "🦊", "🐻", "🐼", "🐨", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🦉", "🦄",
    "🐝", "🦋", "🐢", "🐙", "🐬", "🐳", "🐘", "🦒", "🌵", "🌲", "🍀", "🌻", "🌹", "🍄", "🌙", "⭐",
    "🔥", "🌈", "☂️", "⛄", "🍎", "🍌", "🍉", "🍓", "🍒", "🍍", "🥕", "🌽", "🍞", "🧀", "🍕", "🍩",
    "🍦", "🎂", "🍿", "☕", "⚽", "🎸", "🎈", "🎁", "🚗", "🚀", "⛵", "🚲", "🏠", "🔑", "⏰", "💡",
];

const LETTERS: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // none that look alike

fn random() -> [u8; 32] {
    SecretKey::generate().to_bytes()
}

pub(crate) fn new_code() -> String {
    let random = random();
    random[..8]
        .iter()
        .map(|byte| LETTERS[(byte % 32) as usize] as char)
        .collect()
}

pub(crate) fn is_code(text: &str) -> bool {
    text.len() == 8 && text.bytes().all(|letter| LETTERS.contains(&letter))
}

/// Whoever knows the code can work out where to call.
fn meeting_place(code: &str) -> SecretKey {
    SecretKey::from_bytes(&Sha256::digest(format!("ketchi pairing code {code}")).into())
}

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

/// Waits at the code's meeting place until someone comes and we say yes.
pub(crate) async fn invite(
    shared: &Shared,
    device: &Endpoint,
    code: &str,
    mut answers: mpsc::UnboundedReceiver<bool>,
    changed: &Notify,
) -> Result<Partner, Reason> {
    let inviting = || {
        shared.show(Some(State::Inviting {
            code: code.to_owned(),
        }));
    };
    inviting();
    let place = Endpoint::builder(presets::N0)
        .secret_key(meeting_place(code))
        .alpns(vec![PAIR.to_vec()])
        .bind()
        .await
        .map_err(|_| Reason::Lost)?;
    loop {
        let incoming = tokio::select! {
            incoming = place.accept() => incoming.ok_or(Reason::Lost)?,
            // Someone who sends the code leaves KetChi for a moment, and Android may put it to sleep.
            _ = changed.notified() => {
                place.network_change().await;
                continue;
            }
        };
        let Ok(Ok(visitor)) = tokio::time::timeout(Duration::from_secs(15), incoming).await else {
            continue;
        };
        while answers.try_recv().is_ok() {} // meant for an earlier visitor
        let guest = visitor.remote_id();
        let host = device.id();
        let meet = async {
            let (mut to, mut from) = visitor.accept_bi().await?;
            let promise: [u8; 32] = read(&mut from).await?;
            let ours = random();
            to.write_all(host.as_bytes()).await?;
            to.write_all(&ours).await?;
            let theirs: [u8; 32] = read(&mut from).await?;
            if hash(&[&theirs]) != promise {
                return Err("broke its promise".into());
            }
            Ok::<_, Failure>((to, from, pictures(host, guest, &ours, &theirs)))
        };
        let Ok(Ok((mut to, mut from, pictures))) =
            tokio::time::timeout(Duration::from_secs(15), meet).await
        else {
            continue;
        };
        shared.show(Some(State::Asked { pictures }));
        let yes = tokio::select! {
            answer = tokio::time::timeout(ANSWER_WITHIN, answers.recv()) => answer == Ok(Some(true)),
            _ = visitor.closed() => false,
        };
        if !yes {
            let _ = to.write_all(&[0]).await;
            let _ = to.finish();
            let _ = tokio::time::timeout(Duration::from_secs(2), to.stopped()).await;
            inviting();
            continue;
        }
        let partner = Partner {
            id: guest,
            room: new_code(),
            hosts: true,
        };
        let told = async {
            to.write_all(&[1]).await?;
            to.write_all(partner.room.as_bytes()).await?;
            to.finish()?;
            read::<1>(&mut from).await // so both have it, or neither
        };
        if let Ok(Ok(_)) = tokio::time::timeout(Duration::from_secs(15), told).await {
            let _ = tokio::time::timeout(Duration::from_secs(2), place.close()).await;
            return Ok(partner);
        }
        inviting();
    }
}

/// Goes to the code's meeting place and asks to be let in.
pub(crate) async fn join(
    shared: &Shared,
    device: &Endpoint,
    code: &str,
) -> Result<Partner, Reason> {
    shared.show(Some(State::Looking));
    let place = meeting_place(code).public();
    let find = tokio::time::timeout(FIND_FOR, device.connect(place, PAIR));
    let Ok(Ok(meeting)) = find.await else {
        return Err(Reason::NotFound);
    };
    let ask = async {
        let (mut to, mut from) = meeting.open_bi().await?;
        let ours = random();
        to.write_all(&hash(&[&ours])).await?;
        let host = EndpointId::from_bytes(&read(&mut from).await?)?;
        let theirs: [u8; 32] = read(&mut from).await?;
        to.write_all(&ours).await?;
        let pictures = pictures(host, device.id(), &theirs, &ours);
        Ok::<(SendStream, RecvStream, EndpointId, String), Failure>((to, from, host, pictures))
    };
    let asked = tokio::time::timeout(Duration::from_secs(15), ask).await;
    let Ok(Ok((mut to, mut from, host, pictures))) = asked else {
        return Err(Reason::Lost);
    };
    shared.show(Some(State::AwaitingYes { pictures }));
    let answer = async {
        let [yes] = read(&mut from).await?;
        if yes == 0 {
            return Ok(None);
        }
        let room = String::from_utf8(read::<8>(&mut from).await?.to_vec())?;
        if !is_code(&room) {
            return Err("not a room".into());
        }
        to.write_all(&[1]).await?;
        to.finish()?;
        let _ = tokio::time::timeout(Duration::from_secs(5), to.stopped()).await;
        Ok::<_, Failure>(Some(room))
    };
    match tokio::time::timeout(ANSWER_WITHIN + Duration::from_secs(10), answer).await {
        Ok(Ok(Some(room))) => Ok(Partner {
            id: host,
            room,
            hosts: false,
        }),
        Ok(Ok(None)) => Err(Reason::Refused),
        _ => Err(Reason::Lost),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn someone_in_between_changes_the_pictures() {
        let [host, guest, between] = [1, 2, 3].map(|n| SecretKey::from_bytes(&[n; 32]).public());
        let honest = pictures(host, guest, &[4; 32], &[5; 32]);
        assert_eq!(honest, pictures(host, guest, &[4; 32], &[5; 32]));
        assert_ne!(honest, pictures(between, guest, &[4; 32], &[5; 32]));
        assert_ne!(honest, pictures(host, between, &[4; 32], &[5; 32]));
        let mut different = PICTURES.to_vec();
        different.sort();
        different.dedup();
        assert_eq!(different.len(), 64);
    }

    #[test]
    fn codes_fit_what_people_type() {
        for _ in 0..100 {
            let code = new_code();
            assert!(code.len() == 8 && code.bytes().all(|letter| LETTERS.contains(&letter)));
        }
    }
}
