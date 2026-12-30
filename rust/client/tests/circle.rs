//! A host and several guests, each in a room of its own on a real relay, as on real phones.

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use ketchi_client::{Circle, Party, Presence, MOST_GUESTS};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, watch};
use tokio::time::sleep;

const LENGTH: i64 = 5_700_000;
const HOST: &str = "00000000-0000-4000-8000-0000000000aa";

async fn start_relay() -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    let app = ketchi_relay::app(ketchi_core::POLL_HOLD, Duration::from_secs(1), Default::default());
    tokio::spawn(async move { axum::serve(listener, app).await });
    address
}

/// A connection that takes `delay` each way and can be cut.
async fn link(relay: SocketAddr, delay: Duration) -> (String, watch::Sender<bool>) {
    let (switch, up) = watch::channel(true);
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((phone, _)) = listener.accept().await {
            if !*up.borrow() {
                continue;
            }
            let Ok(relay) = TcpStream::connect(relay).await else { continue };
            let ((phone_in, phone_out), (relay_in, relay_out)) = (phone.into_split(), relay.into_split());
            let mut up = up.clone();
            tokio::spawn(async move {
                tokio::select! {
                    _ = late(phone_in, relay_out, delay) => {}
                    _ = late(relay_in, phone_out, delay) => {}
                    Ok(_) = up.wait_for(|up| !up) => {}
                }
            });
        }
    });
    (format!("http://{address}"), switch)
}

async fn late(mut from: impl AsyncRead + Unpin, mut to: impl AsyncWrite + Unpin, delay: Duration) {
    let (queue, mut due) = mpsc::unbounded_channel::<(tokio::time::Instant, Vec<u8>)>();
    let read = async move {
        let mut buffer = [0; 4096];
        while let Ok(n @ 1..) = from.read(&mut buffer).await {
            let _ = queue.send((tokio::time::Instant::now() + delay, buffer[..n].to_vec()));
        }
    };
    let write = async move {
        while let Some((at, bytes)) = due.recv().await {
            tokio::time::sleep_until(at).await;
            if to.write_all(&bytes).await.is_err() {
                return;
            }
        }
    };
    tokio::join!(read, write);
}

/// A player that does what it's told.
struct Player {
    playing: bool,
    position: f64,
    speed: f64,
    loads: bool,
    updated: Instant,
    /// Every change of playing or place that it didn't make itself.
    changes: usize,
}

impl Player {
    fn new() -> Player {
        Player { playing: false, position: 0.0, speed: 1.0, loads: false, updated: Instant::now(), changes: 0 }
    }

    fn advance(&mut self) {
        let elapsed = self.updated.elapsed().as_secs_f64() * 1_000.0;
        self.updated = Instant::now();
        if self.playing && !self.loads {
            self.position += elapsed * self.speed;
        }
    }
}

struct Guest {
    party: Party,
    player: Player,
}

impl Guest {
    fn join(url: &str, n: usize) -> Guest {
        let party = Party::join(url, &code(n), &format!("00000000-0000-4000-8000-00000000000{n}"));
        party.follow_loosely(true);
        party.ask_for_movie();
        party.opened(LENGTH, 0);
        Guest { party, player: Player::new() }
    }

    fn tick(&mut self) {
        self.player.advance();
        let tick = self.party.tick(self.player.position as i64, self.player.loads);
        if let Some(playing) = tick.playing.filter(|playing| *playing != self.player.playing) {
            self.player.playing = playing;
            self.player.changes += 1;
        }
        if let Some(seek) = tick.seek {
            self.player.position = seek as f64;
            self.player.changes += 1;
        }
        self.player.speed = tick.speed as f64;
    }

    fn act(&mut self, playing: bool, position: i64) {
        self.player.advance();
        self.player.playing = playing;
        self.player.position = position as f64;
        self.party.viewer_acted(playing, position);
    }
}

struct Host {
    circle: Circle,
    player: Player,
    heard: Vec<(i64, String)>,
}

impl Host {
    fn new() -> Host {
        let mut circle = Circle::new(HOST);
        circle.opened(LENGTH, 0);
        circle.offer(1, Arc::new(|_, _| Ok(vec![0])));
        Host { circle, player: Player::new(), heard: Vec::new() }
    }

    fn invite(&mut self, url: &str, n: usize) -> bool {
        self.circle.seat(n as i64, &format!("Friend {n}"), url, &code(n))
    }

    fn tick(&mut self) {
        self.player.advance();
        let player = &mut self.player;
        if let Some(order) = self.circle.tick(player.playing, player.position as i64, player.loads) {
            player.playing = order.playing;
            player.position = order.position as f64;
            player.changes += 1;
        }
        self.heard.extend(self.circle.take_signals());
    }

    /// The host's own finger on the screen. The circle only sees the player.
    fn act(&mut self, playing: bool, position: i64) {
        self.player.advance();
        self.player.playing = playing;
        self.player.position = position as f64;
    }

    fn presence(&self, n: usize) -> Presence {
        self.circle.guests().find(|(id, _)| *id == n as i64).unwrap().1
    }
}

fn code(n: usize) -> String {
    format!("ABCD234{n}")
}

async fn run(host: &mut Host, guests: &mut [&mut Guest], seconds: f64) {
    let end = Instant::now() + Duration::from_secs_f64(seconds);
    while Instant::now() < end {
        host.tick();
        guests.iter_mut().for_each(|guest| guest.tick());
        sleep(Duration::from_millis(100)).await;
    }
}

#[track_caller]
fn in_step(host: &Host, guests: &[&Guest], playing: bool) {
    for (at, guest) in guests.iter().enumerate() {
        let apart = guest.player.position - host.player.position;
        assert_eq!((host.player.playing, guest.player.playing), (playing, playing), "guest {at}");
        assert!(apart.abs() < 500.0, "guest {at} is {apart} ms apart");
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn whoever_comes_late_lands_where_the_others_are() {
    let relay = start_relay().await;
    let (url, _up) = link(relay, Duration::from_millis(80)).await;
    let mut host = Host::new();
    assert!(host.invite(&url, 1) && host.invite(&url, 2));
    let mut first = Guest::join(&url, 1);
    run(&mut host, &mut [&mut first], 2.0).await;
    host.act(true, 600_000);
    run(&mut host, &mut [&mut first], 3.0).await;
    in_step(&host, &[&first], true);
    let (hosts, firsts) = (host.player.changes, first.player.changes);

    let mut late = Guest::join(&url, 2);
    run(&mut host, &mut [&mut first, &mut late], 3.0).await;
    in_step(&host, &[&first, &late], true);
    assert_eq!((host.player.changes, first.player.changes), (hosts, firsts), "somebody noticed");
}

#[tokio::test(flavor = "multi_thread")]
async fn pauses_and_jumps_reach_everybody_once() {
    let relay = start_relay().await;
    let (url, _up) = link(relay, Duration::from_millis(80)).await;
    let mut host = Host::new();
    let (mut a, mut b, mut c) = (Guest::join(&url, 1), Guest::join(&url, 2), Guest::join(&url, 3));
    (1..=3).for_each(|n| assert!(host.invite(&url, n)));
    run(&mut host, &mut [&mut a, &mut b, &mut c], 2.0).await;
    host.act(true, 0);
    run(&mut host, &mut [&mut a, &mut b, &mut c], 2.0).await;
    in_step(&host, &[&a, &b, &c], true);

    // The host pauses, jumps while paused, and goes on.
    for (playing, position) in [(false, 5_000), (false, 900_000), (true, 900_000), (true, 300_000)] {
        host.act(playing, position);
        let before = host.player.changes;
        run(&mut host, &mut [&mut a, &mut b, &mut c], 2.0).await;
        in_step(&host, &[&a, &b, &c], playing);
        assert_eq!(host.player.changes, before, "it came back to the host");
    }
    // A guest does the same.
    for (playing, position) in [(false, 310_000), (false, 1_200_000), (true, 1_200_000), (true, 60_000)] {
        b.act(playing, position);
        let before = (host.player.changes, b.player.changes);
        run(&mut host, &mut [&mut a, &mut b, &mut c], 2.0).await;
        in_step(&host, &[&a, &b, &c], playing);
        assert_eq!((host.player.changes, b.player.changes), (before.0 + 1, before.1), "more than one change");
    }
    // Then nothing moves any more.
    let quiet = |host: &Host, a: &Guest, b: &Guest, c: &Guest| (host.player.changes, a.player.changes, b.player.changes, c.player.changes);
    let before = quiet(&host, &a, &b, &c);
    run(&mut host, &mut [&mut a, &mut b, &mut c], 12.0).await;
    in_step(&host, &[&a, &b, &c], true);
    assert_eq!(quiet(&host, &a, &b, &c), before);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_very_slow_connection_is_not_taken_for_a_wish() {
    let relay = start_relay().await;
    let (url, _up) = link(relay, Duration::from_millis(40)).await;
    let (far, _far) = link(relay, Duration::from_millis(1_300)).await;
    let mut host = Host::new();
    let (mut near, mut distant) = (Guest::join(&url, 1), Guest::join(&url, 2));
    assert!(host.invite(&url, 1) && host.invite(&far, 2));
    run(&mut host, &mut [&mut near, &mut distant], 14.0).await;
    host.act(true, 100_000);
    run(&mut host, &mut [&mut near, &mut distant], 16.0).await;
    host.act(false, 200_000);
    run(&mut host, &mut [&mut near, &mut distant], 5.0).await;
    in_step(&host, &[&near, &distant], false);
    assert_eq!(host.player.changes, 0);
}

#[tokio::test(flavor = "multi_thread")]
async fn two_at_the_same_moment_end_up_in_one_place() {
    let relay = start_relay().await;
    let (url, _up) = link(relay, Duration::from_millis(80)).await;
    let mut host = Host::new();
    let (mut a, mut b) = (Guest::join(&url, 1), Guest::join(&url, 2));
    assert!(host.invite(&url, 1) && host.invite(&url, 2));
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    host.act(true, 100_000);
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;

    // One pauses while the other jumps.
    a.act(false, 102_000);
    b.act(true, 700_000);
    run(&mut host, &mut [&mut a, &mut b], 4.0).await;
    in_step(&host, &[&a, &b], host.player.playing);

    // All three at once.
    host.act(true, 50_000);
    a.act(true, 1_000_000);
    b.act(true, 2_000_000);
    run(&mut host, &mut [&mut a, &mut b], 4.0).await;
    in_step(&host, &[&a, &b], true);
    let place = host.player.position;
    assert!([50_000.0, 1_000_000.0, 2_000_000.0].iter().any(|at| (0.0..6_000.0).contains(&(place - at))), "{place}");

    // Whatever comes first, nobody goes on alone.
    for gap in [30, 90, 170, 260] {
        a.act(false, 1_500_000);
        run(&mut host, &mut [&mut a, &mut b], gap as f64 / 1_000.0).await;
        b.act(true, 2_500_000);
        run(&mut host, &mut [&mut a, &mut b], 3.0).await;
        in_step(&host, &[&a, &b], host.player.playing);
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn a_guest_who_drops_out_stops_nobody_and_finds_back() {
    let relay = start_relay().await;
    let (url, _up) = link(relay, Duration::from_millis(80)).await;
    let (shaky, up) = link(relay, Duration::from_millis(80)).await;
    let mut host = Host::new();
    let (mut a, mut b) = (Guest::join(&url, 1), Guest::join(&shaky, 2));
    assert!(host.invite(&url, 1) && host.invite(&url, 2));
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    host.act(true, 100_000);
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    in_step(&host, &[&a, &b], true);
    let before = (host.player.changes, a.player.changes);

    up.send(false).unwrap();
    run(&mut host, &mut [&mut a, &mut b], 10.0).await;
    in_step(&host, &[&a], true);
    assert_eq!(host.presence(2), Presence::Away);
    assert!(!b.player.playing, "alone and offline, the movie should wait");

    // Meanwhile the others jump.
    host.act(true, 800_000);
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    up.send(true).unwrap();
    run(&mut host, &mut [&mut a, &mut b], 5.0).await;
    in_step(&host, &[&a, &b], true);
    assert_eq!(host.presence(2), Presence::Here);

    // Closing the movie and opening it again, faster than anyone looks.
    std::mem::replace(&mut b, Guest::join(&shaky, 2)).party.leave();
    run(&mut host, &mut [&mut a, &mut b], 5.0).await;
    assert!(b.player.playing && (b.player.position - host.player.position).abs() < 1_000.0);
    run(&mut host, &mut [&mut a, &mut b], 12.0).await; // the last bit it goes a little faster, as in a room of two
    in_step(&host, &[&a, &b], true);
    assert_eq!((host.player.changes, a.player.changes), (before.0, before.1 + 1), "only the jump was seen");
}

#[tokio::test(flavor = "multi_thread")]
async fn everybody_waits_for_the_host_but_not_for_a_guest() {
    let relay = start_relay().await;
    let (url, _up) = link(relay, Duration::from_millis(40)).await;
    let mut host = Host::new();
    let (mut a, mut b) = (Guest::join(&url, 1), Guest::join(&url, 2));
    assert!(host.invite(&url, 1) && host.invite(&url, 2));
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    host.act(true, 100_000);
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;

    b.player.loads = true;
    run(&mut host, &mut [&mut a, &mut b], 4.0).await;
    in_step(&host, &[&a], true);
    b.player.loads = false;
    let place = b.player.position;
    run(&mut host, &mut [&mut a, &mut b], 3.0).await;
    assert!((2_500.0..4_000.0).contains(&(b.player.position - place)), "it watches on before it jumps");
    run(&mut host, &mut [&mut a, &mut b], 8.0).await;
    in_step(&host, &[&a, &b], true);

    host.player.loads = true;
    run(&mut host, &mut [&mut a, &mut b], 4.0).await;
    assert!(host.player.playing && !a.player.playing && !b.player.playing);
    host.player.loads = false;
    run(&mut host, &mut [&mut a, &mut b], 3.0).await;
    in_step(&host, &[&a, &b], true);
    assert_eq!(host.player.changes, 0);
}

#[tokio::test(flavor = "multi_thread")]
async fn two_hosts_do_not_disturb_each_other() {
    let relay = start_relay().await;
    let url = format!("http://{relay}");
    let mut host = Host::new();
    let mut other = Host::new();
    other.circle = Circle::new("00000000-0000-4000-8000-0000000000bb");
    other.circle.opened(LENGTH, 0);
    assert!(host.invite(&url, 1) && other.invite(&url, 1));
    host.act(true, 100_000);
    other.act(true, 2_000_000);
    for _ in 0..30 {
        host.tick();
        other.tick();
        sleep(Duration::from_millis(100)).await;
    }
    assert_eq!((host.player.changes, other.player.changes), (0, 0));
    assert!(host.presence(1) != Presence::Here && other.presence(1) != Presence::Here);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_fourth_guest_is_refused() {
    let relay = start_relay().await;
    let url = format!("http://{relay}");
    let mut host = Host::new();
    (1..=MOST_GUESTS).for_each(|n| assert!(host.invite(&url, n)));
    assert!(!host.invite(&url, 4));
    assert!(host.invite(&url, 2), "somebody who has a seat keeps it");
    let mut third = Guest::join(&url, 3);
    run(&mut host, &mut [&mut third], 2.0).await;
    assert_eq!(host.presence(3), Presence::Here);
    // A free seat can be taken.
    host.circle.unseat(1);
    assert!(host.invite(&url, 4));
}

#[tokio::test(flavor = "multi_thread")]
async fn feelings_and_messages_reach_the_others_with_a_name() {
    let relay = start_relay().await;
    let url = format!("http://{relay}");
    let mut host = Host::new();
    let (mut a, mut b) = (Guest::join(&url, 1), Guest::join(&url, 2));
    assert!(host.invite(&url, 1) && host.invite(&url, 2));
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    a.party.send_signal(r#"{"type":"chat","words":"hello","from":"Friend 2"}"#.into());
    a.party.send_signal(r#"{"type":"lighter?"}"#.into());
    run(&mut host, &mut [&mut a, &mut b], 1.5).await;
    let theirs = b.party.take_signals();
    assert_eq!(theirs.len(), 1, "{theirs:?}");
    assert!(theirs[0].contains("hello") && theirs[0].contains("Friend 1") && !theirs[0].contains("Friend 2"));
    assert_eq!(a.party.take_signals(), Vec::<String>::new(), "it came back");
    assert_eq!(host.heard.len(), 2);

    host.circle.send_signal(r#"{"type":"react","what":"LOVE"}"#);
    run(&mut host, &mut [&mut a, &mut b], 1.0).await;
    assert_eq!((a.party.take_signals().len(), b.party.take_signals().len()), (1, 1));
}

#[tokio::test(flavor = "multi_thread")]
async fn guests_stream_the_movie_side_by_side() {
    let relay = start_relay().await;
    let (quick, _up) = link(relay, Duration::from_millis(5)).await;
    let (slow, up) = link(relay, Duration::from_millis(5)).await;
    let movie: Arc<Vec<u8>> = Arc::new((0..3_000_000_u32).map(|n| (n % 251) as u8).collect());
    let mut host = Host::new();
    let from = movie.clone();
    host.circle.offer(
        movie.len() as u64,
        Arc::new(move |at, length| {
            let at = at as usize;
            Ok(from[at..(at + length).min(from.len())].to_vec())
        }),
    );
    let (mut a, mut b) = (Guest::join(&quick, 1), Guest::join(&slow, 2));
    assert!(host.invite(&quick, 1) && host.invite(&quick, 2));
    run(&mut host, &mut [&mut a, &mut b], 2.0).await;
    assert_eq!((a.party.offered_size(), b.party.offered_size()), (Some(3_000_000), Some(3_000_000)));

    // One of them is cut off. The other one gets everything.
    up.send(false).unwrap();
    let reader = a.party.movie_reader();
    let whole = tokio::task::spawn_blocking(move || {
        let mut got = Vec::new();
        let began = Instant::now();
        while got.len() < 3_000_000 && began.elapsed() < Duration::from_secs(20) {
            got.extend(reader.read(got.len() as u64, Duration::from_millis(500)).unwrap_or_default());
        }
        got
    });
    assert!(whole.await.unwrap() == *movie);
}
