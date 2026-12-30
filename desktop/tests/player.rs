//! The real mpv, without window and sound. Where mpv is missing, these say so and pass.

mod common;

use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use common::*;
use ketchi_client::Status;
use ketchi_desktop::mpv::{check, look_into, Engine};
use ketchi_desktop::watch::{Now, Player, Source, What};

fn movie(name: &str) -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/movies").join(name)
}

fn engine() -> Option<Engine> {
    if let Err(problem) = check() {
        assert!(std::env::var("KETCHI_NEEDS_MPV").unwrap_or_default().is_empty(), "{problem}");
        eprintln!("NOT TESTED: {problem}");
        return None;
    }
    Some(Engine::new(false).unwrap())
}

#[track_caller]
fn until(player: &mut Engine, what: &str, done: impl Fn(&Now) -> bool) -> Now {
    let began = Instant::now();
    loop {
        let now = player.now();
        if done(&now) {
            return now;
        }
        assert!(began.elapsed().as_secs() < 10, "waited too long: {what}, {now:?}");
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn opens_mkv_with_ten_bits_and_mp4() {
    let Some(mut player) = engine() else { return };
    for name in ["ten-bit.mkv", "plain.mp4"] {
        player.open(Source::File(movie(name)), 20_000);
        let now = until(&mut player, name, |now| now.ready);
        assert!((59_000..61_000).contains(&now.duration), "{now:?}");
        assert!(now.position == 20_000 && !now.playing && !now.failed, "{now:?}");

        player.set_playing(true);
        let began = Instant::now();
        std::thread::sleep(Duration::from_secs(1));
        let played = until(&mut player, "to play", |now| now.position > 20_500).position - 20_000;
        let passed = began.elapsed().as_millis() as i64;
        assert!((played - passed).abs() < 250, "{name}: {played} ms played in {passed} ms");

        player.seek(45_000);
        let now = until(&mut player, "to jump", |now| now.ready);
        assert!((45_000..45_300).contains(&now.position), "{now:?}");
        player.set_playing(false);
        player.seek(10_010); // between two pictures
        assert_eq!(until(&mut player, "a paused jump", |now| now.ready).position, 10_010);

        player.seek(59_000);
        player.set_playing(true);
        let end = until(&mut player, "the end", |now| now.ended);
        assert_eq!(end.position, end.duration);
        player.seek(5_000);
        until(&mut player, "back from the end", |now| now.ready && !now.ended && now.position < 6_000);
        let about = look_into(&movie(name)).unwrap();
        assert_eq!((about.height, about.audio_tracks), (Some(180), 1));
    }
}

#[test]
fn a_file_that_is_no_movie_fails_without_hanging() {
    let Some(mut player) = engine() else { return };
    let file = folder("nonsense").join("nonsense.mkv");
    std::fs::write(&file, vec![7; 100_000]).unwrap();
    player.open(Source::File(file.clone()), 0);
    until(&mut player, "the failure", |now| now.failed);
    assert!(look_into(&file).is_none());
    player.open(Source::File(movie("plain.mp4")), 0);
    assert!(!until(&mut player, "the next one", |now| now.ready).failed);
}

/// One has the movie, the other streams it. Both players are real, and the connection breaks once.
#[test]
fn two_real_players_stay_in_step_while_one_streams() {
    let (Some(first), Some(second)) = (engine(), engine()) else { return };
    let relay = relay();
    let way = Way::to(relay);
    let mut a = Bunny::join(&format!("http://{relay}"), 1, What::Ours(movie("ten-bit.mkv")), first, 0);
    let mut b = Bunny::join(&way.url, 2, What::Theirs, second, 0);
    both(&mut a, &mut b, 20, "to meet", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    a.play(true);
    in_step(&mut a, &mut b, 120);
    b.seek(30_000);
    both(&mut a, &mut b, 10, "a to follow", |a, _| a.at() >= 30_000);
    in_step(&mut a, &mut b, 120);
    a.play(false);
    both(&mut a, &mut b, 10, "the pause", |a, b| !a.plays() && !b.plays() && (a.at() - b.at()).abs() <= 45);

    way.set(false);
    both(&mut a, &mut b, 10, "to lose each other", |_, b| b.watch.status == Status::Connecting);
    way.set(true);
    both(&mut a, &mut b, 20, "to meet again", |a, b| a.watch.status == Status::Together && b.watch.status == Status::Together);
    b.play(true);
    in_step(&mut a, &mut b, 120);
    a.leave();
    b.leave();
}
