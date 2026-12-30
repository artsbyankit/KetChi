//! Two simulated phones watch together through a slow connection to a real relay.

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use ketchi_client::{Party, Status, Subtitles, Tick};
use ketchi_core::SubtitleFormat;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, watch};
use tokio::time::sleep;

async fn start_relay() -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    serve(listener, Duration::from_secs(1));
    address
}

fn serve(listener: TcpListener, grace: Duration) {
    let app = ketchi_relay::app(ketchi_core::POLL_HOLD, grace, Default::default());
    tokio::spawn(async move { axum::serve(listener, app).await });
}

/// Forwards to the relay, delivering everything `delay` late in each direction.
async fn slow_link(relay: SocketAddr, delay: Duration) -> String {
    breakable_link(relay, delay).await.0
}

/// The same, with a switch: while it is `false`, connections are cut and new ones refused.
async fn breakable_link(relay: SocketAddr, delay: Duration) -> (String, watch::Sender<bool>) {
    let (switch, up) = watch::channel(true);
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((phone, _)) = listener.accept().await {
            if !*up.borrow() {
                continue;
            }
            let (phone_in, phone_out) = phone.into_split();
            let Ok(relay) = TcpStream::connect(relay).await else {
                continue;
            };
            let (relay_in, relay_out) = relay.into_split();
            let mut up = up.clone();
            tokio::spawn(async move {
                tokio::select! {
                    _ = delayed(phone_in, relay_out, delay) => {}
                    _ = delayed(relay_in, phone_out, delay) => {}
                    Ok(_) = up.wait_for(|up| !up) => {}
                }
            });
        }
    });
    (format!("http://{address}"), switch)
}

async fn delayed(
    mut from: impl AsyncRead + Unpin,
    mut to: impl AsyncWrite + Unpin,
    delay: Duration,
) {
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

/// Does what MainActivity does with a real player.
struct Phone {
    party: Party,
    playing: bool,
    position: f64,
    speed: f64,
    updated: Instant,
    last: Option<Tick>,
}

impl Phone {
    fn join(url: &str, n: u8) -> Phone {
        let party = Party::join(
            url,
            "ABCD2345",
            &format!("00000000-0000-4000-8000-00000000000{n}"),
        );
        Phone {
            party,
            playing: false,
            position: 0.0,
            speed: 1.0,
            updated: Instant::now(),
            last: None,
        }
    }

    fn advance(&mut self) {
        let elapsed = self.updated.elapsed().as_secs_f64() * 1_000.0;
        self.updated = Instant::now();
        if self.playing {
            self.position += elapsed * self.speed;
        }
    }

    fn tick(&mut self) {
        self.advance();
        let tick = self.party.tick(self.position as i64, false);
        self.playing = tick.playing.unwrap_or(self.playing);
        self.position = tick.seek.map_or(self.position, |seek| seek as f64);
        self.speed = tick.speed as f64;
        self.last = Some(tick);
    }

    fn act(&mut self, playing: bool, position: f64) {
        self.advance();
        self.playing = playing;
        self.position = position;
        self.party.viewer_acted(playing, position as i64);
    }

    fn status(&self) -> Status {
        self.last.unwrap().status
    }
}

async fn watch(a: &mut Phone, b: &mut Phone, time: Duration) {
    let end = Instant::now() + time;
    while Instant::now() < end {
        a.tick();
        b.tick();
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    a.advance();
    b.advance();
}

#[tokio::test(flavor = "multi_thread")]
async fn two_phones_far_apart_stay_together() {
    let relay = start_relay().await;
    // 300 ms and 160 ms round trips: roughly opposite sides of the world.
    let mut a = Phone::join(&slow_link(relay, Duration::from_millis(150)).await, 1);
    let mut b = Phone::join(&slow_link(relay, Duration::from_millis(80)).await, 2);
    a.party.opened(7_200_000, 0);
    b.party.opened(7_200_000, 0);
    watch(&mut a, &mut b, Duration::from_secs(4)).await;
    assert_eq!(
        (a.status(), b.status()),
        (Status::Together, Status::Together)
    );

    a.act(true, 0.0);
    watch(&mut a, &mut b, Duration::from_secs(8)).await;
    println!(
        "after play: {:.0} ms apart",
        (a.position - b.position).abs()
    );
    assert!(a.playing && b.playing);
    assert!((a.position - b.position).abs() < 100.0);

    b.act(true, 3_600_000.0);
    watch(&mut a, &mut b, Duration::from_secs(8)).await;
    println!(
        "after seek: {:.0} ms apart",
        (a.position - b.position).abs()
    );
    assert!(a.position > 3_600_000.0 && b.position > 3_600_000.0);
    assert!((a.position - b.position).abs() < 100.0);

    let paused_at = a.position;
    a.act(false, paused_at);
    watch(&mut a, &mut b, Duration::from_secs(1)).await;
    println!(
        "after pause: {:.0} ms apart",
        (a.position - b.position).abs()
    );
    assert!(!a.playing && !b.playing);
    assert!((a.position - b.position).abs() <= 40.0);
}

#[tokio::test(flavor = "multi_thread")]
async fn leaving_pauses_the_partner() {
    let relay = format!("http://{}", start_relay().await);
    let mut a = Phone::join(&relay, 1);
    let mut b = Phone::join(&relay, 2);
    a.party.opened(60_000, 0);
    b.party.opened(60_000, 0);
    watch(&mut a, &mut b, Duration::from_millis(500)).await;
    a.act(true, 0.0);
    watch(&mut a, &mut b, Duration::from_millis(500)).await;
    assert!(b.playing);

    a.party.leave();
    tokio::time::sleep(Duration::from_millis(300)).await;
    b.tick();
    assert!(!b.playing);
    assert_eq!(b.status(), Status::WaitingForPartner);
}

#[tokio::test(flavor = "multi_thread")]
async fn waiting_for_a_streamed_movie_keeps_the_partners_place() {
    let url = slow_link(start_relay().await, Duration::from_millis(50)).await;
    let (mut a, mut b) = (Phone::join(&url, 1), Phone::join(&url, 2));
    a.party.opened(7_200_000, 0);
    b.party.opened(7_200_000, 0);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;

    // `b` is still loading at the start when `a` jumps ahead.
    a.act(true, 600_000.0);
    tokio::time::sleep(Duration::from_secs(1)).await;
    b.party.tick(0, true);
    b.party.hold(false);
    tokio::time::sleep(Duration::from_secs(1)).await;
    let tick = b.party.tick(0, true);
    assert_eq!(tick.playing, Some(false));
    let position = tick.seek.expect("b should load where a is");
    assert!((600_500..602_500).contains(&position), "{position}");
    a.tick();
    assert!((a.position - position as f64).abs() < 100.0 && !a.playing);

    b.party.hold(true);
    tokio::time::sleep(Duration::from_millis(500)).await;
    a.tick();
    assert!(a.playing && a.position >= position as f64);
}

/// The movie usually opens before the first look at the room, which must not wait for a change.
#[tokio::test(flavor = "multi_thread")]
async fn connecting_is_quick_even_if_the_movie_opens_first() {
    let url = slow_link(start_relay().await, Duration::from_millis(50)).await;
    let mut phone = Phone::join(&url, 1);
    phone.party.opened(7_200_000, 0);
    tokio::time::sleep(Duration::from_secs(3)).await;
    phone.tick();
    assert_eq!(phone.status(), Status::WaitingForPartner);
}

fn subtitles(text: &str) -> Subtitles {
    Subtitles {
        format: SubtitleFormat::Srt,
        content: text.repeat(20_000).into_bytes(),
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn subtitles_travel_to_a_partner_who_has_none() {
    let relay = start_relay().await;
    let mut a = Phone::join(&slow_link(relay, Duration::from_millis(150)).await, 1);
    let mut b = Phone::join(&slow_link(relay, Duration::from_millis(80)).await, 2);
    a.party.opened(60_000, 0);
    b.party.opened(60_000, 0);
    a.party.share_subtitles(subtitles("hello"));
    watch(&mut a, &mut b, Duration::from_secs(5)).await;
    assert_eq!(b.party.take_subtitles(), Some(subtitles("hello")));
    assert_eq!(b.party.take_subtitles(), None);
    assert_eq!(a.party.take_subtitles(), None);
    assert_eq!(
        (a.status(), b.status()),
        (Status::Together, Status::Together)
    );

    // Once both have their own, each keeps them.
    b.party.share_subtitles(subtitles("hola"));
    watch(&mut a, &mut b, Duration::from_secs(3)).await;
    assert_eq!(a.party.take_subtitles(), None);
    assert_eq!(b.party.take_subtitles(), None);
}

/// Two phones, already playing. The first one's connection can be cut.
async fn playing_pair(relay: SocketAddr) -> (Phone, Phone, watch::Sender<bool>) {
    let (url, switch) = breakable_link(relay, Duration::from_millis(50)).await;
    let mut a = Phone::join(&url, 1);
    let mut b = Phone::join(&format!("http://{relay}"), 2);
    a.party.opened(7_200_000, 0);
    b.party.opened(7_200_000, 0);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    a.act(true, 600_000.0);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    assert!(a.playing && b.playing);
    (a, b, switch)
}

#[tokio::test(flavor = "multi_thread")]
async fn a_pause_pressed_during_a_short_outage_still_arrives() {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let relay = listener.local_addr().unwrap();
    serve(listener, Duration::from_secs(6));
    let (mut a, mut b, switch) = playing_pair(relay).await;

    switch.send(false).unwrap();
    watch(&mut a, &mut b, Duration::from_secs(1)).await;
    let paused_at = a.position;
    a.act(false, paused_at);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    assert!(!a.playing && b.playing);

    switch.send(true).unwrap();
    watch(&mut a, &mut b, Duration::from_secs(3)).await;
    assert!(!a.playing && !b.playing);
    assert!((a.position - paused_at).abs() <= 40.0 && (b.position - paused_at).abs() <= 40.0);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_long_outage_pauses_both_and_they_can_carry_on() {
    let (mut a, mut b, switch) = playing_pair(start_relay().await).await;
    switch.send(false).unwrap();
    watch(&mut a, &mut b, Duration::from_secs(12)).await;
    assert!(!a.playing && !b.playing);
    assert_eq!(
        (a.status(), b.status()),
        (Status::Connecting, Status::WaitingForPartner)
    );

    switch.send(true).unwrap();
    watch(&mut a, &mut b, Duration::from_secs(3)).await;
    assert_eq!(
        (a.status(), b.status()),
        (Status::Together, Status::Together)
    );
    assert!((a.position - b.position).abs() <= 40.0);
    let resume_at = b.position;
    b.act(true, resume_at);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    assert!(a.playing && b.playing);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_relay_restart_keeps_their_place() {
    // The relay runs on its own runtime, so that shutting it down cuts every connection.
    let start = |address: SocketAddr| {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let listener = std::net::TcpListener::bind(address).unwrap();
        listener.set_nonblocking(true).unwrap();
        let address = listener.local_addr().unwrap();
        let entered = runtime.enter();
        serve(
            TcpListener::from_std(listener).unwrap(),
            Duration::from_secs(1),
        );
        drop(entered);
        (runtime, address)
    };
    let (first, relay) = start("127.0.0.1:0".parse().unwrap());
    let (mut a, mut b, _switch) = playing_pair(relay).await;
    a.party.share_subtitles(subtitles("hello"));
    watch(&mut a, &mut b, Duration::from_secs(1)).await;
    assert!(b.party.take_subtitles().is_some());
    let before = a.position;
    first.shutdown_background();
    watch(&mut a, &mut b, Duration::from_secs(1)).await;
    let (second, _) = start(relay);
    watch(&mut a, &mut b, Duration::from_secs(4)).await;

    assert_eq!(
        (a.status(), b.status()),
        (Status::Together, Status::Together)
    );
    assert!(a.position >= before && a.position < before + 6_000.0);
    assert!((a.position - b.position).abs() <= 40.0);
    let resume_at = a.position;
    a.act(true, resume_at);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    assert!(a.playing && b.playing);
    assert_eq!(
        b.party.take_subtitles(),
        None,
        "the same subtitles were delivered twice"
    );
    second.shutdown_background();
}

#[tokio::test(flavor = "multi_thread")]
async fn a_movie_can_be_streamed_from_the_partner() {
    let url = slow_link(start_relay().await, Duration::from_millis(75)).await;
    let movie: Arc<Vec<u8>> = Arc::new((0..12_345_678u32).map(|n| (n ^ (n >> 11)) as u8).collect());
    let (host, guest) = (Phone::join(&url, 1), Phone::join(&url, 2));
    host.party.opened(7_200_000, 0);
    guest.party.ask_for_movie();
    tokio::time::sleep(Duration::from_secs(2)).await;
    assert!(host.party.partner_asks());
    assert_eq!(guest.party.offered_size(), None);

    let file = movie.clone();
    let read = move |from: u64, length: usize| {
        let end = file.len().min(from as usize + length);
        Ok(file[from as usize..end].to_vec())
    };
    host.party.offer_movie(movie.len() as u64, Arc::new(read));
    tokio::time::sleep(Duration::from_secs(1)).await;
    assert!(!host.party.partner_asks());
    assert_eq!(guest.party.offered_size(), Some(movie.len() as u64));

    // Players look at the end of the file first, then read from the start.
    let reader = guest.party.movie_reader();
    let streamed = tokio::task::spawn_blocking(move || {
        let read = |at: usize| loop {
            if let Some(part) = reader.read(at as u64, Duration::from_millis(100)) {
                return part;
            }
        };
        assert_eq!(read(12_345_000).len(), 678);
        let started = Instant::now();
        let mut streamed = Vec::new();
        while streamed.len() < 12_345_678 {
            streamed.extend(read(streamed.len()));
        }
        let megabits = streamed.len() as f64 * 8e-6 / started.elapsed().as_secs_f64();
        println!("streamed at {megabits:.0} Mbit/s");
        assert!(
            megabits > 20.0,
            "too slow for a good copy: {megabits:.0} Mbit/s"
        );
        streamed
    });
    assert!(streamed.await.unwrap() == *movie);
}

/// The TV has the movie, the phone is between it and the partner.
#[tokio::test(flavor = "multi_thread")]
async fn a_phone_passes_the_tvs_movie_on() {
    let movie: Arc<Vec<u8>> = Arc::new((0..4_000_321u32).map(|n| (n * 7 % 251) as u8).collect());
    let home = format!("http://{}", start_relay().await);
    let far = slow_link(start_relay().await, Duration::from_millis(50)).await;
    let id = |n| format!("00000000-0000-4000-8000-00000000000{n}");
    let tv = Party::join(&home, "HOMETV23", &id(1));
    let phone_at_home = Party::join(&home, "HOMETV23", &id(2));
    let phone_far = Party::join(&far, "COUPLE23", &id(2));
    let partner = Party::join(&far, "COUPLE23", &id(3));
    sleep(Duration::from_millis(500)).await;

    partner.ask_for_movie();
    phone_at_home.ask_for_movie();
    sleep(Duration::from_secs(1)).await;
    assert!(phone_far.partner_asks() && tv.partner_asks());
    let file = movie.clone();
    tv.offer_movie(
        movie.len() as u64,
        Arc::new(move |from, length| {
            Ok(file[from as usize..file.len().min(from as usize + length)].to_vec())
        }),
    );
    sleep(Duration::from_secs(1)).await;
    let size = phone_at_home.offered_size().unwrap();
    phone_at_home.pass_movie(&phone_far, size);
    sleep(Duration::from_secs(1)).await;
    assert_eq!(partner.offered_size(), Some(movie.len() as u64));

    let reader = partner.movie_reader();
    let streamed = tokio::task::spawn_blocking(move || {
        let mut streamed = Vec::new();
        let until = Instant::now() + Duration::from_secs(30);
        while streamed.len() < 4_000_321 && Instant::now() < until {
            if let Some(part) = reader.read(streamed.len() as u64, Duration::from_millis(200)) {
                streamed.extend(part);
            }
        }
        streamed
    });
    assert!(streamed.await.unwrap() == *movie);
}

#[tokio::test(flavor = "multi_thread")]
async fn call_messages_arrive_once_and_in_order() {
    let relay = start_relay().await;
    let link = slow_link(relay, Duration::from_millis(60)).await;
    let a = Party::join(&link, "CALL2345", "00000000-0000-4000-8000-000000000001");
    let b = Party::join(&link, "CALL2345", "00000000-0000-4000-8000-000000000002");
    sleep(Duration::from_millis(1500)).await;
    let sent: Vec<String> = (0..20).map(|n| format!("message {n}")).collect();
    for text in &sent {
        a.send_signal(text.clone());
    }
    let mut got = Vec::new();
    for _ in 0..80 {
        got.extend(b.take_signals());
        sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(got, sent);
    assert!(a.take_signals().is_empty());
    assert!(!a.ice_servers().is_empty());
}

#[tokio::test(flavor = "multi_thread")]
async fn after_a_smaller_copy_is_offered_nothing_comes_from_the_original() {
    let url = slow_link(start_relay().await, Duration::from_millis(75)).await;
    let (host, guest) = (Phone::join(&url, 1), Phone::join(&url, 2));
    host.party.opened(7_200_000, 0);
    guest.party.ask_for_movie();
    tokio::time::sleep(Duration::from_secs(1)).await;
    let of = |what: u8| Arc::new(move |_: u64, length: usize| Ok(vec![what; length]));
    host.party.offer_movie(20_000_000, of(1));
    tokio::time::sleep(Duration::from_secs(1)).await;
    let reader = guest.party.movie_reader();
    let read = move |at: u64| loop {
        if let Some(part) = reader.read(at, Duration::from_millis(100)) {
            return part[0];
        }
    };
    let read = tokio::task::spawn_blocking(move || {
        assert_eq!(read(0), 1);
        assert_eq!(read(600_000), 1);
        read
    })
    .await
    .unwrap();

    host.party.offer_movie(10_000_000, of(2));
    tokio::time::sleep(Duration::from_secs(1)).await;
    assert_eq!(guest.party.offered_size(), Some(10_000_000));
    tokio::task::spawn_blocking(move || {
        for at in [0, 600_000, 1_200_000, 5_000_000] {
            assert_eq!(read(at), 2, "a piece of the original at {at}");
        }
    })
    .await
    .unwrap();
}

/// Prints how long a player would wait, directly and with a phone in between. Run it with --nocapture.
async fn waits(between: bool, jump_every: usize) -> (f64, f64) {
    const SIZE: usize = 60_000_000;
    let home = slow_link(start_relay().await, Duration::from_millis(4)).await;
    let far = slow_link(start_relay().await, Duration::from_millis(50)).await;
    let id = |n| format!("00000000-0000-4000-8000-00000000000{n}");
    let tv = Party::join(if between { &home } else { &far }, "HOMETV23", &id(1));
    let home_phone = Party::join(&home, "HOMETV23", &id(2));
    let far_phone = Party::join(&far, "COUPLE23", &id(2));
    let partner = Party::join(&far, if between { "COUPLE23" } else { "HOMETV23" }, &id(3));
    sleep(Duration::from_millis(500)).await;
    partner.ask_for_movie();
    if between {
        home_phone.ask_for_movie();
    }
    sleep(Duration::from_secs(1)).await;
    let of = |at: u64| (at % 251) as u8;
    tv.offer_movie(
        SIZE as u64,
        Arc::new(move |from, length| {
            let end = (from + length as u64).min(SIZE as u64);
            Ok((from..end).map(of).collect())
        }),
    );
    sleep(Duration::from_secs(1)).await;
    if between {
        home_phone.pass_movie(&far_phone, SIZE as u64);
        sleep(Duration::from_secs(1)).await;
    }
    let reader = partner.movie_reader();
    let result = tokio::task::spawn_blocking(move || {
        let (mut at, mut got, mut longest) = (0usize, 0usize, 0f64);
        let started = Instant::now();
        let mut pieces = 0;
        while got < 25_000_000 {
            let asked = Instant::now();
            let part = loop {
                if let Some(part) = reader.read(at as u64, Duration::from_millis(200)) {
                    break part;
                }
                assert!(asked.elapsed() < Duration::from_secs(60), "nothing for a minute at {at}");
            };
            assert!(part.iter().enumerate().all(|(n, byte)| *byte == of((at + n) as u64)), "damaged at {at}");
            longest = longest.max(asked.elapsed().as_secs_f64());
            got += part.len();
            at += part.len();
            pieces += 1;
            if jump_every > 0 && pieces % jump_every == 0 || at >= SIZE {
                at = (at * 7 + 13_000_000) % (SIZE - 1_000_000);
            }
        }
        (got as f64 * 8e-6 / started.elapsed().as_secs_f64(), longest)
    });
    result.await.unwrap()
}

#[tokio::test(flavor = "multi_thread")]
async fn a_phone_in_between_costs_little() {
    for jump_every in [0, 6, 2] {
        let (direct, passed) = tokio::join!(waits(false, jump_every), waits(true, jump_every));
        println!("a jump every {jump_every}: direct {:.0} Mbit/s, longest wait {:.1} s; passed on {:.0} Mbit/s, longest wait {:.1} s", direct.0, direct.1, passed.0, passed.1);
        assert!(passed.1 < 3.0, "a player would stop");
    }
}

/// Another release of the same movie is often a few seconds longer. A pause still has to stop both.
#[tokio::test(flavor = "multi_thread")]
async fn a_pause_stops_both_even_if_their_movies_differ() {
    let url = slow_link(start_relay().await, Duration::from_millis(60)).await;
    let (mut a, mut b) = (Phone::join(&url, 1), Phone::join(&url, 2));
    a.party.opened(7_200_000, 0);
    b.party.opened(7_190_000, 0);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    // Before they begin, they are told.
    assert_eq!(a.status(), Status::DifferentLengths);

    a.act(true, 0.0);
    watch(&mut a, &mut b, Duration::from_secs(3)).await;
    assert!(a.playing && b.playing);
    let at = b.position;
    b.act(false, at);
    watch(&mut a, &mut b, Duration::from_secs(2)).await;
    assert!(!a.playing && !b.playing);
    assert_eq!((a.status(), b.status()), (Status::Together, Status::Together));
    assert!((a.position - b.position).abs() <= 40.0);
}

/// A line that all connections share, such as a home's upload.
async fn narrow_link(relay: SocketAddr, bytes_per_second: f64) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    let free_at = Arc::new(tokio::sync::Mutex::new(tokio::time::Instant::now()));
    tokio::spawn(async move {
        while let Ok((phone, _)) = listener.accept().await {
            let Ok(relay) = TcpStream::connect(relay).await else { continue };
            let ((mut from_phone, mut to_phone), (mut from_relay, mut to_relay)) =
                (phone.into_split(), relay.into_split());
            let free_at = free_at.clone();
            tokio::spawn(async move {
                let mut buffer = [0; 4096];
                while let Ok(n @ 1..) = from_phone.read(&mut buffer).await {
                    let until = {
                        let mut free_at = free_at.lock().await;
                        *free_at = (*free_at).max(tokio::time::Instant::now())
                            + Duration::from_secs_f64(n as f64 / bytes_per_second);
                        *free_at
                    };
                    tokio::time::sleep_until(until).await;
                    if to_relay.write_all(&buffer[..n]).await.is_err() {
                        return;
                    }
                }
            });
            tokio::spawn(async move { tokio::io::copy(&mut from_relay, &mut to_phone).await });
        }
    });
    format!("http://{address}")
}

/// Asked for all at once, no piece would arrive in time, and all of them would begin anew for ever.
#[tokio::test(flavor = "multi_thread")]
async fn a_movie_comes_through_slow_internet_too() {
    let relay = start_relay().await;
    // 1.2 Mbit/s
    let host = Phone::join(&narrow_link(relay, 150_000.0).await, 1);
    let guest = Phone::join(&slow_link(relay, Duration::from_millis(40)).await, 2);
    host.party.opened(7_200_000, 0);
    guest.party.ask_for_movie();
    sleep(Duration::from_secs(1)).await;
    host.party.offer_movie(60_000_000, Arc::new(|_, length| Ok(vec![7; length])));
    sleep(Duration::from_secs(1)).await;
    let reader = guest.party.movie_reader();
    let (came, longest) = tokio::task::spawn_blocking(move || {
        let (began, mut at, mut last, mut longest) = (Instant::now(), 0, Instant::now(), 0f64);
        while began.elapsed() < Duration::from_secs(55) {
            if let Some(part) = reader.read(at, Duration::from_millis(200)) {
                at += part.len() as u64;
                longest = longest.max(last.elapsed().as_secs_f64());
                last = Instant::now();
            }
        }
        (at, longest.max(last.elapsed().as_secs_f64()))
    })
    .await
    .unwrap();
    let used = came as f64 / (55.0 * 150_000.0);
    println!("{:.0}% of the line used, longest wait {longest:.1} s", used * 100.0);
    assert!(used > 0.75 && longest < 15.0);
}
