//! A relay as it runs on the phone that hosts, a connection to it that can break, and a player without a picture.
#![allow(dead_code)]

use std::io::{Read, Write};
use std::net::{Shutdown, SocketAddr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use ketchi_desktop::watch::{Address, Now, Player, Source, Watch, What};

pub const ROOM: &str = "ABCD2345";

pub fn id(n: u8) -> String {
    format!("00000000-0000-4000-8000-00000000000{n}")
}

/// Runs until the test is over.
pub fn relay() -> SocketAddr {
    let (sender, address) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build().unwrap().block_on(async {
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            sender.send(listener.local_addr().unwrap()).unwrap();
            let app = ketchi_relay::app(ketchi_core::POLL_HOLD, Duration::from_secs(1), Default::default());
            axum::serve(listener, app).await.unwrap();
        });
    });
    address.recv().unwrap()
}

/// A way to the relay with a switch. While it is off, connections are cut and new ones refused.
pub struct Way {
    pub url: String,
    up: Arc<AtomicBool>,
    open: Arc<Mutex<Vec<TcpStream>>>,
}

impl Way {
    pub fn to(relay: SocketAddr) -> Way {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let up = Arc::new(AtomicBool::new(true));
        let open = Arc::new(Mutex::new(Vec::new()));
        let (is_up, all) = (up.clone(), open.clone());
        std::thread::spawn(move || {
            for visitor in listener.incoming().flatten() {
                if !is_up.load(Ordering::SeqCst) {
                    continue;
                }
                let inside = TcpStream::connect(relay).unwrap();
                all.lock().unwrap().extend([visitor.try_clone().unwrap(), inside.try_clone().unwrap()]);
                pass_on(visitor.try_clone().unwrap(), inside.try_clone().unwrap());
                pass_on(inside, visitor);
            }
        });
        Way { url, up, open }
    }

    pub fn set(&self, up: bool) {
        self.up.store(up, Ordering::SeqCst);
        if !up {
            for stream in self.open.lock().unwrap().drain(..) {
                let _ = stream.shutdown(Shutdown::Both);
            }
        }
    }
}

fn pass_on(mut from: TcpStream, mut to: TcpStream) {
    std::thread::spawn(move || {
        let mut buffer = vec![0; 64 * 1024];
        while let Ok(count @ 1..) = from.read(&mut buffer) {
            if to.write_all(&buffer[..count]).is_err() {
                break;
            }
        }
        let _ = to.shutdown(Shutdown::Both);
        let _ = from.shutdown(Shutdown::Both);
    });
}

/// Behaves like a player that needs a moment for every jump.
pub struct Pretend {
    pub length: i64,
    pub jump: Duration,
    /// The movie has run out.
    pub starved: bool,
    pub opened: usize,
    position: f64,
    playing: bool,
    speed: f64,
    at: Instant,
    busy_until: Option<Instant>,
    open: bool,
}

impl Pretend {
    pub fn new(length: i64) -> Pretend {
        Pretend {
            length,
            jump: Duration::from_millis(150),
            starved: false,
            opened: 0,
            position: 0.0,
            playing: false,
            speed: 1.0,
            at: Instant::now(),
            busy_until: None,
            open: false,
        }
    }

    fn busy(&self) -> bool {
        self.busy_until.is_some_and(|until| Instant::now() < until)
    }

    fn advance(&mut self) {
        let elapsed = self.at.elapsed().as_secs_f64() * 1_000.0;
        self.at = Instant::now();
        if self.playing && self.open && !self.starved && !self.busy() {
            self.position = (self.position + elapsed * self.speed).min(self.length as f64);
        }
    }
}

impl Player for Pretend {
    fn open(&mut self, _: Source, at: i64) {
        self.open = true;
        self.opened += 1;
        self.playing = false;
        self.seek(at);
    }
    fn close(&mut self) {
        self.open = false;
    }
    fn set_playing(&mut self, playing: bool) {
        self.advance();
        self.playing = playing;
    }
    fn seek(&mut self, to: i64) {
        self.position = to as f64;
        self.at = Instant::now();
        self.busy_until = Some(Instant::now() + self.jump);
    }
    fn set_speed(&mut self, speed: f32) {
        self.advance();
        self.speed = f64::from(speed);
    }
    fn now(&mut self) -> Now {
        self.advance();
        let ready = self.open && !self.busy();
        Now {
            position: self.position as i64,
            duration: if self.open { self.length } else { 0 },
            playing: self.playing,
            ready,
            buffering: !ready || self.starved,
            ended: self.position as i64 >= self.length,
            enough: !self.starved,
            failed: false,
        }
    }
}

/// One of the two, with a player.
pub struct Bunny<P> {
    pub watch: Watch,
    pub player: P,
}

impl<P: Player> Bunny<P> {
    pub fn join(url: &str, n: u8, what: What, mut player: P, at: i64) -> Bunny<P> {
        let address = Address { relay: url, room: ROOM, client_id: &id(n) };
        let watch = Watch::join(&address, what, &mut player, at, &folder(&format!("bunny{n}")));
        Bunny { watch, player }
    }

    pub fn follow(&mut self) {
        self.watch.follow(&mut self.player);
    }
    pub fn play(&mut self, playing: bool) {
        self.watch.set_playing(&mut self.player, playing);
    }
    pub fn seek(&mut self, to: i64) {
        self.watch.seek(&mut self.player, to);
    }
    pub fn at(&mut self) -> i64 {
        self.player.now().position
    }
    pub fn plays(&mut self) -> bool {
        self.player.now().playing
    }
    pub fn leave(mut self) {
        self.watch.leave(&mut self.player);
    }
}

pub fn folder(name: &str) -> PathBuf {
    let folder = std::env::temp_dir().join(format!("ketchi-desktop-{}-{name}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&folder).unwrap();
    folder
}

/// Lets both follow the party ten times a second until `done`, or fails after `seconds`.
#[track_caller]
pub fn both<P: Player, Q: Player>(
    a: &mut Bunny<P>,
    b: &mut Bunny<Q>,
    seconds: u64,
    what: &str,
    mut done: impl FnMut(&mut Bunny<P>, &mut Bunny<Q>) -> bool,
) {
    let began = Instant::now();
    loop {
        a.follow();
        b.follow();
        if done(a, b) {
            return;
        }
        assert!(
            began.elapsed().as_secs() < seconds,
            "waited too long: {what}. {:?} {:?} / {:?} {:?}",
            a.watch.status, a.watch.now, b.watch.status, b.watch.now
        );
        std::thread::sleep(Duration::from_millis(50));
    }
}

/// They stay together for a while, both playing.
#[track_caller]
pub fn in_step<P: Player, Q: Player>(a: &mut Bunny<P>, b: &mut Bunny<Q>, within: i64) {
    let apart = |a: &mut Bunny<P>, b: &mut Bunny<Q>| (a.at() - b.at()).abs();
    both(a, b, 12, "to be in step", |a, b| a.plays() && b.plays() && !a.watch.now.buffering && !b.watch.now.buffering && apart(a, b) <= within);
    let until = Instant::now() + Duration::from_millis(1_500);
    both(a, b, 5, "to stay in step", |a, b| {
        let now = apart(a, b);
        assert!(now <= within + 60, "{now} ms apart");
        Instant::now() > until
    });
}
