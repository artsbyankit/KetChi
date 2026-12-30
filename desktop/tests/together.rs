//! Sync, reconnecting, streaming and messages against a real relay, with players that only pretend.

mod common;

use std::sync::atomic::AtomicBool;
use std::time::{Duration, Instant};

use common::*;
use ketchi_client::{Party, Status};
use ketchi_desktop::movie::{to_offer, PartnerMovie, Reading};
use ketchi_desktop::post::{Place, Post};
use ketchi_desktop::watch::{News, What};

const LENGTH: i64 = 600_000;

fn ours() -> What {
    What::Ours("no-such-movie.mkv".into())
}

fn pair(way: &Way, relay: std::net::SocketAddr) -> (Bunny<Pretend>, Bunny<Pretend>) {
    let mut a = Bunny::join(&way.url, 1, ours(), Pretend::new(LENGTH), 0);
    let mut b = Bunny::join(&format!("http://{relay}"), 2, ours(), Pretend::new(LENGTH), 0);
    both(&mut a, &mut b, 10, "to meet", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    (a, b)
}

#[test]
fn play_pause_and_jumps_reach_the_other_side() {
    let relay = relay();
    let (mut a, mut b) = pair(&Way::to(relay), relay);
    a.play(true);
    in_step(&mut a, &mut b, 100);
    b.seek(300_000);
    both(&mut a, &mut b, 5, "a to jump", |a, _| a.at() >= 300_000);
    in_step(&mut a, &mut b, 100);
    b.play(false);
    both(&mut a, &mut b, 5, "a to pause", |a, _| !a.plays());
    both(&mut a, &mut b, 5, "the same picture", |a, b| (a.at() - b.at()).abs() <= 40);
    a.seek(1_000);
    both(&mut a, &mut b, 5, "a paused jump", |a, b| a.at() == 1_000 && b.at() == 1_000 && !b.plays());
}

#[test]
fn slow_jumps_dont_repeat_for_ever() {
    let relay = relay();
    let mut slow = Pretend::new(LENGTH);
    slow.jump = Duration::from_millis(1_600);
    let mut a = Bunny::join(&format!("http://{relay}"), 1, ours(), Pretend::new(LENGTH), 0);
    let mut b = Bunny::join(&format!("http://{relay}"), 2, ours(), slow, 0);
    both(&mut a, &mut b, 10, "to meet", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    a.play(true);
    a.seek(200_000);
    in_step(&mut a, &mut b, 250);
}

#[test]
fn a_pause_during_an_outage_is_not_lost() {
    let relay = relay();
    let way = Way::to(relay);
    let (mut a, mut b) = pair(&way, relay);
    a.play(true);
    in_step(&mut a, &mut b, 100);
    way.set(false);
    both(&mut a, &mut b, 10, "a to notice", |a, _| a.watch.status == Status::Connecting);
    assert!(a.plays(), "whoever has the movie goes on alone");
    a.play(false);
    let place = a.at();
    way.set(true);
    both(&mut a, &mut b, 15, "to meet again", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    both(&mut a, &mut b, 5, "the pause", |a, b| !a.plays() && !b.plays() && (a.at() - b.at()).abs() <= 40);
    assert!((a.at() - place).abs() < 1_500, "{} instead of {place}", a.at());
    // Whoever led alone says once more where they are when the two meet. A person's hand comes later than that.
    let settled = Instant::now() + Duration::from_millis(800);
    both(&mut a, &mut b, 5, "to settle", |_, _| Instant::now() > settled);
    b.play(true);
    in_step(&mut a, &mut b, 100);
}

#[test]
fn whoever_comes_back_lands_where_the_movie_is() {
    let relay = relay();
    let (mut a, b) = pair(&Way::to(relay), relay);
    a.play(true);
    let began = Instant::now();
    b.leave();
    while !a.watch.news.contains(&News::PartnerGone) {
        a.follow();
        assert!(began.elapsed().as_secs() < 5);
        std::thread::sleep(Duration::from_millis(50));
    }
    a.seek(400_000);
    assert!(a.plays(), "the movie goes on");
    let mut b = Bunny::join(&format!("http://{relay}"), 2, ours(), Pretend::new(LENGTH), 0);
    both(&mut a, &mut b, 10, "b to land", |_, b| b.at() >= 400_000 && b.plays());
    in_step(&mut a, &mut b, 100);
    assert!(a.at() < 420_000);
}

/// Bytes that are different everywhere.
fn content(size: usize) -> Vec<u8> {
    (0..size as u32).map(|n| (n.wrapping_mul(2_654_435_761) >> 13) as u8).collect()
}

fn file_with(content: &[u8]) -> std::path::PathBuf {
    let file = folder("movie").join("movie.mkv");
    std::fs::write(&file, content).unwrap();
    file
}

fn wait_for<T>(seconds: u64, what: &str, mut look: impl FnMut() -> Option<T>) -> T {
    let began = Instant::now();
    loop {
        if let Some(found) = look() {
            return found;
        }
        assert!(began.elapsed().as_secs() < seconds, "waited too long: {what}");
        std::thread::sleep(Duration::from_millis(20));
    }
}

#[test]
fn a_streamed_movie_arrives_unchanged_even_when_the_connection_breaks() {
    let relay = relay();
    let way = Way::to(relay);
    let movie = content(20_000_000);
    let sender = Party::join(&format!("http://{relay}"), ROOM, &id(1));
    let (size, read) = to_offer(&file_with(&movie)).unwrap();
    let watcher = Party::join(&way.url, ROOM, &id(2));
    watcher.ask_for_movie();
    wait_for(10, "the question", || sender.partner_asks().then_some(()));
    sender.offer_movie(size, read);
    let size = wait_for(10, "the offer", || watcher.offered_size());
    assert_eq!(size, movie.len() as u64);

    let partners = PartnerMovie::new(size, watcher.movie_reader());
    let mut reading = Reading::new(partners.clone());
    let go_on = AtomicBool::new(false);
    let mut buffer = vec![0; 100_000];
    let mut got: Vec<u8> = Vec::new();
    let mut broken = false;
    loop {
        match reading.read(&mut buffer, &go_on).unwrap() {
            0 => break,
            count => got.extend(&buffer[..count]),
        }
        if !broken && got.len() > 6_000_000 {
            broken = true;
            way.set(false);
            std::thread::sleep(Duration::from_millis(1_500));
            way.set(true);
        }
    }
    assert!(got == movie, "{} bytes, not the same", got.len());

    // As a player does: the end first, then the middle.
    for at in [19_999_000, 10_000_123, 0] {
        reading.seek(at as u64);
        let count = reading.read(&mut buffer, &go_on).unwrap();
        assert!(count > 0 && buffer[..count] == movie[at..at + count]);
    }
    // Leaving must not wait for a piece that never comes.
    way.set(false);
    reading.seek(15_000_000);
    let closing = partners.clone();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(300));
        closing.close();
    });
    let began = Instant::now();
    assert_eq!(reading.read(&mut buffer, &go_on), None);
    assert!(began.elapsed() < Duration::from_secs(2));
}

#[test]
fn we_send_our_movie_to_whoever_asks() {
    let relay = relay();
    let url = format!("http://{relay}");
    let movie = content(3_000_000);
    let mut a = Bunny::join(&url, 1, What::Ours(file_with(&movie)), Pretend::new(LENGTH), 0);
    let mut b = Bunny::join(&url, 2, What::Theirs, Pretend::new(LENGTH), 0);
    both(&mut a, &mut b, 10, "b to open it", |_, b| b.player.opened == 1);
    assert!(a.watch.news.contains(&News::Sharing));
    let size = b.watch.party().offered_size().unwrap();
    let mut reading = Reading::new(PartnerMovie::new(size, b.watch.party().movie_reader()));
    let mut got = vec![0; movie.len()];
    let mut filled = 0;
    while filled < got.len() {
        filled += reading.read(&mut got[filled..], &AtomicBool::new(false)).unwrap();
    }
    assert!(got == movie);
    both(&mut a, &mut b, 10, "to be together", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    b.play(true);
    in_step(&mut a, &mut b, 100);
}

#[test]
fn both_wait_while_a_streamed_movie_loads() {
    let relay = relay();
    let url = format!("http://{relay}");
    let mut a = Bunny::join(&url, 1, What::Ours(file_with(&content(1_000))), Pretend::new(LENGTH), 0);
    let mut b = Bunny::join(&url, 2, What::Theirs, Pretend::new(LENGTH), 0);
    both(&mut a, &mut b, 10, "to meet", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    a.play(true);
    in_step(&mut a, &mut b, 100);
    b.player.starved = true;
    both(&mut a, &mut b, 5, "a to wait", |a, b| !a.plays() && b.watch.is_loading());
    b.player.starved = false;
    both(&mut a, &mut b, 5, "to go on", |a, b| a.plays() && b.plays());
    in_step(&mut a, &mut b, 100);
}

#[test]
fn letters_arrive_once_and_in_order() {
    let relay = relay();
    let way = Way::to(relay);
    let place = |url: &str, n| Some(Place { address: url.to_owned(), room: ROOM.to_owned(), client_id: id(n) });
    let (ours, theirs) = (folder("post1"), folder("post2"));
    let a = Post::start(&ours);
    let b = Post::start(&theirs);
    a.say("written while you were away");
    a.set_place(place(&way.url, 1));
    b.set_place(place(&format!("http://{relay}"), 2));
    let words = |post: &Post| -> Vec<String> { post.chat.latest(100).into_iter().map(|line| line.words).collect() };
    wait_for(15, "the first", || (words(&b).len() == 1).then_some(()));

    way.set(false);
    for n in 1..=3 {
        a.say(&format!("message {n} 🩵"));
    }
    b.say("and back");
    std::thread::sleep(Duration::from_millis(500));
    way.set(true);
    wait_for(40, "the rest", || (words(&b).len() == 5 && words(&a).len() == 5).then_some(()));
    let from_a: Vec<_> = b.chat.latest(100).into_iter().filter(|line| !line.ours).map(|line| line.words).collect();
    assert_eq!(from_a, ["written while you were away", "message 1 🩵", "message 2 🩵", "message 3 🩵"]);

    // A heart finds its message, and everything is still there after a restart.
    let last = b.chat.latest(100).into_iter().rfind(|line| !line.ours).unwrap();
    b.love(&last.id, true);
    wait_for(15, "the heart", || a.chat.latest(100).iter().any(|line| line.loved).then_some(()));
    wait_for(15, "the receipts", || (!a.is_waiting() && !b.is_waiting()).then_some(()));
    a.stop();
    b.stop();
    let again = ketchi_desktop::chat::Chat::open(&ours).latest(100);
    assert_eq!(again.len(), 5);
    assert!(again.iter().any(|line| line.loved && line.words == "message 3 🩵"));
}

#[test]
fn an_old_ketchi_still_gets_our_messages() {
    let relay = relay();
    let mut a = Bunny::join(&format!("http://{relay}"), 1, ours(), Pretend::new(LENGTH), 0);
    let old = Party::join(&format!("http://{relay}"), ROOM, &id(2));
    old.opened(LENGTH, 0);
    let began = Instant::now();
    while a.watch.status != Status::Together {
        a.follow();
        assert!(began.elapsed().as_secs() < 10);
        std::thread::sleep(Duration::from_millis(50));
    }
    assert!(!a.watch.may_be_old(), "it needs time to say that it isn't");
    old.say("hello from long ago");
    while a.watch.said.is_empty() {
        a.follow();
        assert!(began.elapsed().as_secs() < 20);
        std::thread::sleep(Duration::from_millis(50));
    }
    assert_eq!(a.watch.said, ["hello from long ago"]);
}
