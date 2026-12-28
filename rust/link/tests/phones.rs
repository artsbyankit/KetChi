//! Two phones pair and talk over the real internet, so these only run when asked for:
//! `cargo test -p ketchi-link -- --ignored`

use std::path::PathBuf;
use std::time::{Duration, Instant};

use ketchi_link::{Link, Reach, Reason, State};

fn folder(name: &str) -> PathBuf {
    let folder = std::env::temp_dir().join(format!("ketchi-link-{}-{name}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    folder
}

async fn wait<T>(link: &Link, seconds: u64, wanted: impl Fn(State) -> Option<T>) -> T {
    let began = Instant::now();
    loop {
        if let Some(found) = wanted(link.state()) {
            return found;
        }
        assert!(
            began.elapsed().as_secs() < seconds,
            "still {:?}",
            link.state()
        );
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
}

async fn asks_time(link: &Link) -> bool {
    let answer = reqwest::get(format!("{}/time", link.address())).await;
    answer.is_ok_and(|answer| answer.status().is_success())
}

fn connected(state: State) -> Option<()> {
    matches!(state, State::Paired { reach } if reach != Reach::Offline).then_some(())
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "needs the internet"]
async fn two_phones_pair_once_and_find_each_other_again() {
    let [a, b] = ["a", "b"].map(folder);
    let host = Link::start(&a).unwrap();
    let guest = Link::start(&b).unwrap();
    assert_eq!(host.state(), State::Alone);
    assert!(!asks_time(&host).await, "nothing to reach before pairing");

    host.invite();
    let code = wait(&host, 5, |state| match state {
        State::Inviting { code } => Some(code),
        _ => None,
    })
    .await;
    tokio::time::sleep(Duration::from_secs(3)).await; // until the code can be found

    // Refused at first.
    guest.join(&code);
    let asked = |state| match state {
        State::Asked { pictures } => Some(pictures),
        _ => None,
    };
    wait(&host, 40, asked).await;
    host.answer(false);
    wait(&guest, 20, |state| {
        (state
            == State::Failed {
                reason: Reason::Refused,
            })
        .then_some(())
    })
    .await;

    guest.join(&code);
    let ours = wait(&host, 40, asked).await;
    let theirs = wait(&guest, 10, |state| match state {
        State::AwaitingYes { pictures } => Some(pictures),
        _ => None,
    })
    .await;
    assert_eq!(ours, theirs);
    host.answer(true);
    wait(&guest, 40, connected).await;
    wait(&host, 10, connected).await;
    assert_eq!(host.room(), guest.room());
    assert!(asks_time(&host).await && asks_time(&guest).await);

    // Closing and opening KetChi, or updating it, keeps them together without a new code.
    drop((host, guest));
    tokio::time::sleep(Duration::from_secs(3)).await;
    let guest = Link::start(&b).unwrap();
    assert_eq!(
        guest.state(),
        State::Paired {
            reach: Reach::Offline
        }
    );
    assert!(!asks_time(&guest).await, "the partner isn't there");
    let host = Link::start(&a).unwrap();
    wait(&guest, 60, connected).await;
    assert!(asks_time(&guest).await);

    // A stranger doesn't get in.
    host.forget_partner();
    wait(&host, 5, |state| (state == State::Alone).then_some(())).await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "needs the internet"]
async fn a_wrong_code_finds_nobody() {
    let link = Link::start(&folder("lost")).unwrap();
    link.join("AAAABBBB");
    wait(&link, 45, |state| {
        (state
            == State::Failed {
                reason: Reason::NotFound,
            })
        .then_some(())
    })
    .await;
}

/// Needs no internet: the code is on the screen before anything is looked up.
#[tokio::test]
async fn the_code_stays_until_a_new_one_is_wanted() {
    let place = folder("code");
    let code = |state| match state {
        State::Inviting { code } => Some(code),
        _ => None,
    };
    let link = Link::start(&place).unwrap();
    link.invite();
    let first = wait(&link, 5, code).await;
    link.cancel();
    wait(&link, 5, |state| (state == State::Alone).then_some(())).await;
    link.invite();
    assert_eq!(wait(&link, 5, code).await, first);

    link.new_code();
    let second = wait(&link, 5, |state| code(state).filter(|code| *code != first)).await;
    drop(link);
    let link = Link::start(&place).unwrap();
    link.invite();
    assert_eq!(wait(&link, 5, code).await, second);
}
