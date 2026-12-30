//! A movie on somebody's own TV, watched by their partner far away. Directly, and with the phone in between, which does what
//! OwnTv.kt does. The partner's player is an imitation that needs the movie to arrive before it can show it.

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use ketchi_client::{Party, Status};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc;
use tokio::time::sleep;

const LENGTH: i64 = 5_692_224;
const SIZE: u64 = 1_698_572_553;
const BYTES_PER_MS: f64 = SIZE as f64 / LENGTH as f64;

async fn relay() -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    let app = ketchi_relay::app(ketchi_core::POLL_HOLD, Duration::from_secs(1), Default::default());
    tokio::spawn(async move { axum::serve(listener, app).await });
    address
}

async fn link(relay: SocketAddr, delay: u64) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((one, _)) = listener.accept().await {
            let Ok(two) = TcpStream::connect(relay).await else { continue };
            let ((a, b), (c, d)) = (one.into_split(), two.into_split());
            tokio::spawn(late(a, d, delay));
            tokio::spawn(late(c, b, delay));
        }
    });
    format!("http://{address}")
}

async fn late(mut from: tokio::net::tcp::OwnedReadHalf, mut to: tokio::net::tcp::OwnedWriteHalf, delay: u64) {
    let (queue, mut due) = mpsc::unbounded_channel::<(tokio::time::Instant, Vec<u8>)>();
    let read = async move {
        let mut buffer = vec![0; 32 * 1024];
        while let Ok(n @ 1..) = from.read(&mut buffer).await {
            let _ = queue.send((tokio::time::Instant::now() + Duration::from_millis(delay), buffer[..n].to_vec()));
        }
    };
    let write = async move {
        while let Some((at, bytes)) = due.recv().await {
            tokio::time::sleep_until(at).await;
            if to.write_all(&bytes).await.is_err() { return }
        }
    };
    tokio::join!(read, write);
}

/// Something that moves on by itself while it plays.
struct Clock { playing: bool, at: f64, speed: f64, since: Instant }
impl Clock {
    fn new(at: i64, playing: bool) -> Clock { Clock { playing, at: at as f64, speed: 1.0, since: Instant::now() } }
    fn now(&mut self) -> i64 {
        let passed = self.since.elapsed().as_secs_f64() * 1e3;
        self.since = Instant::now();
        if self.playing { self.at += passed * self.speed }
        self.at as i64
    }
    fn set(&mut self, playing: bool, at: i64) { self.now(); self.playing = playing; self.at = at as f64 }
}

struct Loaded { from: f64, to: f64, visit: u32 }

#[derive(Debug, Default)]
struct Evening { jumps: usize, stops: usize, waited: f64, watched: f64, behind: i64 }

async fn evening(between: bool, home_delay: u64, far_delay: u64) -> Evening {
    let (home, far) = (link(relay().await, home_delay).await, link(relay().await, far_delay).await);
    let id = |n| format!("00000000-0000-4000-8000-00000000000{n}");
    let (tv_url, tv_room) = if between { (&home, "HOMETV23") } else { (&far, "COUPLE23") };
    let tv = Party::join(tv_url, tv_room, &id(1));
    let middle = between.then(|| (Arc::new(Party::join(&home, "HOMETV23", &id(2))), Arc::new(Party::join(&far, "COUPLE23", &id(2)))));

    let began = Instant::now();
    let mut tv_player = Clock::new(600_000, true);
    let (mut tv_told, mut tv_together, mut tv_follows) = (false, false, false);
    let mut acts = vec![(26u64, "jump"), (34, "pause"), (37, "play")];

    // OwnTv.kt
    let mut place = Clock::new(0, false);
    let (mut opened, mut couple_told, mut follows, mut together) = (false, false, false, false);
    let (mut tv_wants, mut partner_wants, mut kept_up, mut aligned) = (None, None, Instant::now(), Instant::now());
    let mut asked_tv = None::<Instant>;

    // The partner's phone
    let mut viewer: Option<Arc<Party>> = None;
    let loaded = Arc::new(Mutex::new(Loaded { from: 0.0, to: 0.0, visit: 0 }));
    let over = Arc::new(AtomicBool::new(false));
    let mut screen = Clock::new(0, false);
    let (mut wants_play, mut ready, mut v_opened, mut paused_to_load, mut need) = (false, false, false, false, 2_500.0);
    let mut ran_out = None::<Instant>;
    let mut streaming = false;
    let mut result = Evening::default();
    let mut last = Instant::now();

    while began.elapsed() < Duration::from_secs(48) {
        sleep(Duration::from_millis(100)).await;
        // ---- the TV ----
        let at = tv_player.now();
        let tick = tv.tick(at, false);
        if !tv_told && tick.status != Status::Connecting {
            tv_told = true;
            tv_follows = matches!(tick.status, Status::Together | Status::DifferentLengths);
            tv.opened(LENGTH, at);
        }
        if tv.partner_asks() {
            tv.offer_movie(SIZE, Arc::new(|from, length| Ok(vec![0; length.min((SIZE - from) as usize)])));
        }
        if tick.status != Status::Together { tv_together = false; tv_player.speed = 1.0 }
        else if !tv_together {
            tv_together = true;
            if !tv_follows { tv.viewer_acted(tv_player.playing, at) }
            tv_follows = false;
        } else {
            if let Some(playing) = tick.playing { tv_player.playing = playing }
            if let Some(to) = tick.seek { tv_player.set(tv_player.playing, to) }
            tv_player.speed = tick.speed as f64;
            if acts.first().is_some_and(|(second, _)| began.elapsed().as_secs() >= *second) {
                match acts.remove(0).1 {
                    "jump" => tv_player.set(tv_player.playing, at + 1_200_000),
                    what => tv_player.playing = what == "play",
                }
                let at = tv_player.now();
                tv.viewer_acted(tv_player.playing, at);
            }
        }
        // ---- the phone in between ----
        if let Some((tv_side, couple)) = &middle {
            let tv_tick = tv_side.tick(place.now(), false);
            if !opened && tv_told {
                opened = true;
                let at = tv_player.now();
                place.set(tv_player.playing, at);
                tv_side.opened(LENGTH, at);
                tv_side.viewer_acted(place.playing, at);
            } else if opened && tv_tick.status == Status::Together {
                let acted = tv_tick.playing.is_some() && tv_tick.playing != tv_wants && tv_tick.playing != Some(place.playing);
                if tv_tick.playing.is_some() { tv_wants = tv_tick.playing }
                if acted || tv_tick.seek.is_some() {
                    let to = tv_tick.seek.unwrap_or(place.now());
                    place.set(tv_tick.playing.unwrap_or(place.playing), to);
                    if together { couple.viewer_acted(place.playing, to) }
                }
                if !together { keep_up(&mut place, tv_tick.speed, &mut kept_up) }
            }
            if opened {
                let tick = couple.tick(place.now(), false);
                if !couple_told && tick.status != Status::Connecting {
                    couple_told = true;
                    follows = matches!(tick.status, Status::Together | Status::DifferentLengths);
                    couple.opened(LENGTH, place.now());
                }
                if couple.partner_asks() {
                    if let Some(size) = tv_side.offered_size() { tv_side.pass_movie(couple, size) }
                    else if asked_tv.is_none_or(|t| t.elapsed() > Duration::from_secs(3)) { asked_tv = Some(Instant::now()); tv_side.ask_for_movie() }
                }
                if tick.status != Status::Together || !couple_told { together = false }
                else if !together {
                    together = true;
                    partner_wants = Some(place.playing);
                    if !follows { let at = place.now(); couple.viewer_acted(place.playing, at) }
                    follows = false;
                } else {
                    let acted = tick.playing.is_some() && tick.playing != partner_wants && tick.playing != Some(place.playing);
                    if tick.playing.is_some() { partner_wants = tick.playing }
                    if acted || tick.seek.is_some() {
                        let to = tick.seek.unwrap_or(place.now());
                        place.set(tick.playing.unwrap_or(place.playing), to);
                        tv_wants = Some(place.playing);
                        tv_side.viewer_acted(place.playing, to);
                    } else {
                        keep_up(&mut place, tick.speed, &mut kept_up);
                        if place.playing && (tv_tick.speed - 1.0).abs() > 0.03 && aligned.elapsed() > Duration::from_secs(5) {
                            aligned = Instant::now();
                            tv_side.viewer_acted(true, place.now());
                        }
                    }
                }
            }
        }
        // ---- the partner, who comes after six seconds ----
        let passed = last.elapsed().as_secs_f64();
        last = Instant::now();
        if viewer.is_none() && began.elapsed() > Duration::from_secs(6) {
            let party = Party::join(&far, "COUPLE23", &id(3));
            party.ask_for_movie();
            viewer = Some(Arc::new(party));
        }
        let Some(party) = &viewer else { continue };
        if !streaming && party.offered_size().is_some() {
            streaming = true;
            let (reader, loaded, over) = (party.movie_reader(), loaded.clone(), over.clone());
            std::thread::spawn(move || {
                while !over.load(Ordering::Relaxed) {
                    let (at, visit) = { let l = loaded.lock().unwrap(); (l.to, l.visit) };
                    let byte = (at * BYTES_PER_MS) as u64;
                    if byte >= SIZE { return }
                    if let Some(part) = reader.read(byte, Duration::from_millis(100)) {
                        let mut l = loaded.lock().unwrap();
                        if l.visit == visit { l.to += part.len() as f64 / BYTES_PER_MS }
                    }
                }
            });
        }
        screen.playing = ready && wants_play;
        let at = screen.now();
        let ahead = loaded.lock().unwrap().to - at as f64;
        if ready && ahead <= 50.0 { ready = false; need = 5_000.0 }
        if !ready && streaming && ahead >= need { ready = true }
        let tick = party.tick(at, !ready);
        if let Some(playing) = tick.playing { wants_play = playing }
        if let Some(to) = tick.seek {
            if v_opened { result.jumps += 1 }
            screen.set(false, to);
            let mut l = loaded.lock().unwrap();
            if (to as f64) < l.from || to as f64 > l.to - 500.0 {
                *l = Loaded { from: to as f64, to: to as f64, visit: l.visit + 1 };
                ready = false;
                need = 2_500.0;
            }
        }
        screen.speed = tick.speed as f64;
        if ready && !v_opened { v_opened = true; party.opened(LENGTH, at) }
        let ahead = loaded.lock().unwrap().to - screen.at;
        if paused_to_load {
            if ready && ahead > 10_000.0 { paused_to_load = false; party.hold(true) }
        } else if v_opened && wants_play && !ready {
            let since = *ran_out.get_or_insert(Instant::now());
            if since.elapsed() > Duration::from_millis(700) { ran_out = None; paused_to_load = true; result.stops += 1; party.hold(false) }
        } else { ran_out = None }
        if ready && wants_play { result.watched += passed } else { result.waited += passed }
        result.behind = screen.at as i64 - tv_player.now();
    }
    over.store(true, Ordering::Relaxed);
    result
}

fn keep_up(place: &mut Clock, speed: f32, last: &mut Instant) {
    let ms = last.elapsed().as_millis().min(1_000) as f64;
    *last = Instant::now();
    if place.playing && speed != 1.0 { place.at += (speed as f64 - 1.0) * ms }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 8)]
async fn an_evening_with_the_tv() {
    let (a, b, c, d) = tokio::join!(evening(false, 4, 60), evening(true, 4, 60), evening(true, 150, 60), evening(true, 150, 200));
    for (name, e) in [("straight from the TV", &a), ("through the phone", &b), ("phone with weak Wi-Fi", &c), ("both slow", &d)] {
        println!("{name}: {e:.1?}");
    }
    // One piece after the other, it was 21 and 30 seconds for the last two.
    for (e, patience) in [(a, 8.0), (b, 9.0), (c, 17.0), (d, 24.0)] {
        assert!(e.behind.abs() < 1_500 && e.jumps <= 6 && e.stops <= 3 && e.waited < patience, "{e:?}");
    }
}
