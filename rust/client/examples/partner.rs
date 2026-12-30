//! A pretend partner, for trying the app with only one phone.
//!
//!     cargo run -p ketchi-client --example partner -- http://localhost:8787 PARTYCODE 120000
//!
//! The last number is the movie's length in milliseconds. Type `play`, `pause` or `seek <ms>`.
//! `ask` streams the other phone's movie into a file called `streamed`, and `offer <file>` lets it
//! stream one from here. `say <words>` sends a short message.
//!
//! KETCHI_SLOW=1500000 sends the movie with only so many bits a second. KETCHI_MOVIE=Name tells the other phone which movie
//! this one has open, as the app does.

use std::fs::File;
use std::io::{BufRead, Write};
use std::os::unix::fs::FileExt;
use std::sync::mpsc::{channel, RecvTimeoutError};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use ketchi_client::{update_plan, Party};
use ketchi_core::{Movie, PlanUpdate, Planner};

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [relay, code, length] = args.as_slice() else {
        panic!("usage: partner <relay address> <party code> <movie length in ms>");
    };
    // Two of these can watch together if one gets another ID.
    let id = std::env::var("KETCHI_ID")
        .unwrap_or_else(|_| "00000000-0000-4000-8000-00000000000f".to_owned());
    let party = Party::join(relay, code, &id);
    party.opened(length.parse().expect("length must be a number"), 0);

    if let Ok(name) = std::env::var("KETCHI_MOVIE") {
        let (relay, code, id) = (relay.clone(), code.clone(), id.clone());
        let duration = length.parse().ok();
        std::thread::spawn(move || loop {
            let me = Planner {
                zone: "UTC".into(),
                movie: Some(Movie {
                    name: name.clone(),
                    fingerprint: name.clone(),
                    duration,
                    height: None,
                    audio_tracks: None,
                }),
                web: false,
            };
            let update = PlanUpdate { me, date: None, watching: true, peek: false };
            let _ = update_plan(&relay, &code, &id, &update);
            std::thread::sleep(Duration::from_secs(3));
        });
    }
    let slow: Option<f64> = std::env::var("KETCHI_SLOW").ok().and_then(|bits| bits.parse().ok());
    let line_out = Arc::new(Mutex::new(()));

    let (lines, typed) = channel();
    std::thread::spawn(move || {
        for line in std::io::stdin().lock().lines().map_while(Result::ok) {
            let _ = lines.send(line);
        }
    });

    let (mut playing, mut position, mut speed) = (false, 0.0, 1.0);
    let mut updated = Instant::now();
    let mut shown = Instant::now();
    let mut asked = false;
    loop {
        let line = match typed.recv_timeout(Duration::from_millis(100)) {
            Ok(line) => line,
            Err(RecvTimeoutError::Timeout) => String::new(),
            Err(RecvTimeoutError::Disconnected) => break,
        };
        if playing {
            position += updated.elapsed().as_secs_f64() * 1_000.0 * speed;
        }
        updated = Instant::now();

        if line == "ask" {
            party.ask_for_movie();
            asked = true;
        }
        if let (true, Some(size)) = (asked, party.offered_size()) {
            asked = false;
            let reader = party.movie_reader();
            std::thread::spawn(move || {
                let started = Instant::now();
                let mut file = File::create("streamed").expect("can't write the file");
                let mut at = 0;
                while at < size {
                    if let Some(part) = reader.read(at, Duration::from_millis(500)) {
                        file.write_all(&part).expect("can't write the file");
                        at += part.len() as u64;
                    }
                }
                println!("streamed {size} bytes in {:.1?}", started.elapsed());
            });
        }
        if let Some(text) = line.strip_prefix("say ") {
            party.say(text);
        }
        if let Some(text) = party.take_message() {
            println!("partner says: {text}");
        }
        if let Some(path) = line.strip_prefix("offer ") {
            let file = File::open(path).expect("no such file");
            let size = file.metadata().expect("no such file").len();
            let line_out = line_out.clone();
            // Exactly as the app reads it, see rust/android.
            let read = move |from: u64, length: usize| {
                let mut content = vec![0; length];
                let mut filled = 0;
                while filled < length {
                    match file.read_at(&mut content[filled..], from + filled as u64)? {
                        0 => break,
                        count => filled += count,
                    }
                }
                content.truncate(filled);
                if let Some(bits) = slow {
                    let _one_after_the_other = line_out.lock();
                    std::thread::sleep(Duration::from_secs_f64(filled as f64 * 8.0 / bits));
                }
                Ok(content)
            };
            party.offer_movie(size, Arc::new(read));
        }

        let mut words = line.split_whitespace();
        let acted = match (words.next(), words.next().and_then(|ms| ms.parse().ok())) {
            (Some("play"), _) => {
                playing = true;
                true
            }
            (Some("pause"), _) => {
                playing = false;
                true
            }
            (Some("seek"), Some(ms)) => {
                position = ms;
                true
            }
            _ => false,
        };
        if acted {
            party.viewer_acted(playing, position as i64);
        }

        let tick = party.tick(position as i64, false);
        let changed = tick.seek.is_some() || tick.playing.is_some_and(|p| p != playing);
        playing = tick.playing.unwrap_or(playing);
        position = tick.seek.map_or(position, |ms| ms as f64);
        speed = f64::from(tick.speed);
        if acted || changed || shown.elapsed() > Duration::from_secs(1) {
            shown = Instant::now();
            let clock = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map_or(0, |d| d.as_millis());
            println!(
                "{clock} playing={playing} position={position:.0} speed={speed:.2} {:?}",
                tick.status
            );
        }
    }
    party.leave();
    std::thread::sleep(Duration::from_millis(500)); // let the goodbye go out
}
