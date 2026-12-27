use std::time::{Duration, Instant};

use ketchi_core::Snapshot;
use serde_json::{json, Value};
use tokio::time::sleep;

struct Phone {
    url: String,
    http: reqwest::Client,
}

impl Phone {
    async fn poll(&self, since: i64) -> reqwest::Response {
        self.http
            .get(format!("{}?since={since}", self.url))
            .send()
            .await
            .unwrap()
    }
    async fn post(&self, body: Value) -> reqwest::Response {
        self.http.post(&self.url).json(&body).send().await.unwrap()
    }
    async fn ready(&self, position: i64) -> Snapshot {
        self.post(json!({"type": "ready", "duration": 60_000, "position": position}))
            .await
            .json()
            .await
            .unwrap()
    }
    async fn state(&self, playing: bool, position: i64) -> Snapshot {
        self.post(json!({"type": "state", "playing": playing, "position": position}))
            .await
            .json()
            .await
            .unwrap()
    }
}

/// Starts a relay and returns three phones pointed at the same room.
async fn phones() -> [Phone; 3] {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    let app = ketchi_relay::app(
        Duration::from_millis(300),
        Duration::from_millis(150),
        Default::default(),
    );
    tokio::spawn(async move { axum::serve(listener, app).await });
    [1, 2, 3].map(|n| Phone {
        url: format!("http://{address}/rooms/ABCD2345/00000000-0000-4000-8000-00000000000{n}"),
        http: reqwest::Client::new(),
    })
}

#[tokio::test]
async fn play_seek_and_pause_reach_the_other_phone_quickly() {
    let [a, b, _] = phones().await;
    a.ready(0).await;
    let mut seq = b.ready(0).await.seq;
    for (playing, position) in [(true, 0), (true, 30_000), (false, 31_000)] {
        let waiting = async {
            (
                b.poll(seq).await.json::<Snapshot>().await.unwrap(),
                Instant::now(),
            )
        };
        let acting = async {
            sleep(Duration::from_millis(20)).await;
            let sent = Instant::now();
            a.state(playing, position).await;
            sent
        };
        let ((got, arrived), sent) = tokio::join!(waiting, acting);
        assert!(arrived - sent < Duration::from_millis(100));
        assert_eq!((got.playing, got.position), (playing, Some(position)));
        seq = got.seq;
    }
}

#[tokio::test]
async fn nobody_can_start_until_both_have_opened_the_movie() {
    let [a, b, _] = phones().await;
    a.ready(0).await;
    assert!(!a.state(true, 0).await.playing);
    b.poll(0).await;
    assert!(!a.state(true, 0).await.playing);
    b.ready(0).await;
    assert!(a.state(true, 0).await.playing);
}

#[tokio::test]
async fn a_third_person_cannot_get_in() {
    let [a, b, c] = phones().await;
    a.poll(0).await;
    b.poll(0).await;
    assert_eq!(c.poll(0).await.status(), 409);
}

#[tokio::test]
async fn the_movie_pauses_for_the_other_when_one_disconnects() {
    let [a, b, _] = phones().await;
    a.ready(0).await;
    b.ready(0).await;
    let seq = a.state(true, 5_000).await.seq;
    let dropped = tokio::spawn(async move { b.poll(seq).await });
    let (got, _) = tokio::join!(
        async { a.poll(seq).await.json::<Snapshot>().await.unwrap() },
        async {
            sleep(Duration::from_millis(20)).await;
            dropped.abort();
        }
    );
    assert!(!got.playing && !got.partner_here);
    let position = got.position.unwrap();
    assert!((5_150..5_400).contains(&position), "{position}");
}

#[tokio::test]
async fn the_second_phone_does_not_override_the_saved_position() {
    let [a, b, _] = phones().await;
    assert_eq!(a.ready(42_000).await.position, Some(42_000));
    assert_eq!(b.ready(7).await.position, Some(42_000));
}

#[tokio::test]
async fn subtitles_reach_the_partner_and_nobody_else() {
    let [a, b, c] = phones().await;
    b.poll(0).await;
    let share = |size: usize, format: &str| {
        a.http
            .post(format!("{}/subtitles/{format}", a.url))
            .body(vec![b'x'; size])
            .send()
    };
    assert_eq!(share(200_000, "srt").await.unwrap().status(), 200);
    assert_eq!(share(2_000_000, "srt").await.unwrap().status(), 413);
    assert_eq!(share(10, "exe").await.unwrap().status(), 400);

    assert!(b
        .poll(0)
        .await
        .json::<Snapshot>()
        .await
        .unwrap()
        .subtitles
        .is_some());
    assert!(a
        .poll(0)
        .await
        .json::<Snapshot>()
        .await
        .unwrap()
        .subtitles
        .is_none());
    let fetch = |phone: &Phone| phone.http.get(format!("{}/subtitles", phone.url)).send();
    assert_eq!(
        fetch(&b).await.unwrap().bytes().await.unwrap().len(),
        200_000
    );
    assert_eq!(fetch(&c).await.unwrap().status(), 404);
}

#[tokio::test]
async fn malformed_actions_are_refused() {
    let [a, ..] = phones().await;
    for bad in [
        json!(null),
        json!({}),
        json!({"type": "ready"}),
        json!({"type": "state", "playing": true, "position": -1}),
    ] {
        assert!(a.post(bad).await.status().is_client_error());
    }
}

#[tokio::test]
async fn a_message_reaches_only_the_partner() {
    let [a, b, _] = phones().await;
    let say = |text: &str| a.post(json!({"type": "say", "text": text}));
    a.ready(0).await;
    b.ready(0).await;
    let mine: Snapshot = say("Wait for me").await.json().await.unwrap();
    assert_eq!(mine.partner_said, None);
    let first = b.ready(0).await.partner_said.unwrap();
    assert_eq!(first.text, "Wait for me");

    // Saying the same thing again is a new message.
    say("Wait for me").await;
    let second = b.ready(0).await.partner_said.unwrap();
    assert_ne!(first.id, second.id);

    // Coming back later doesn't bring up old messages.
    b.post(json!({"type": "leave"})).await;
    assert_eq!(b.ready(0).await.partner_said, None);

    assert_eq!(say(" ").await.status(), 400);
    assert_eq!(say(&"é".repeat(101)).await.status(), 400);
}

#[tokio::test]
async fn the_next_movie_starts_at_its_beginning() {
    let [a, b, _] = phones().await;
    let open = |duration: i64| json!({"type": "ready", "duration": duration, "position": 0});
    a.post(open(60_000)).await;
    b.post(open(60_000)).await;
    a.post(json!({"type": "state", "playing": false, "position": 60_000}))
        .await;

    // One of them comes back with another movie while the other still sees the end of the last one.
    a.post(json!({"type": "leave"})).await;
    let room: Snapshot = a.post(open(90_000)).await.json().await.unwrap();
    assert_eq!(room.position, Some(0));
    b.post(json!({"type": "leave"})).await;
    let room: Snapshot = b.post(open(90_000)).await.json().await.unwrap();
    assert_eq!(room.position, Some(0));

    // Coming back to the same movie, or with another copy of it, keeps the place.
    a.post(json!({"type": "state", "playing": false, "position": 40_000}))
        .await;
    b.post(json!({"type": "leave"})).await;
    let room: Snapshot = b.post(open(80_000)).await.json().await.unwrap();
    assert_eq!(room.position, Some(40_000));
}

#[tokio::test]
async fn a_pinned_message_stays_until_either_takes_it_down() {
    let [a, b, _] = phones().await;
    a.ready(0).await;
    b.ready(0).await;
    a.post(json!({"type": "pin", "text": "Wait for me"})).await;
    // It's still there while its writer is away.
    a.post(json!({"type": "leave"})).await;
    let theirs = b.ready(0).await.pinned.unwrap();
    assert_eq!((theirs.text.as_str(), theirs.mine), ("Wait for me", false));
    assert!(a.ready(0).await.pinned.unwrap().mine);

    b.post(json!({"type": "unpin"})).await;
    assert_eq!(a.ready(0).await.pinned, None);
    assert_eq!(
        a.post(json!({"type": "pin", "text": " "})).await.status(),
        400
    );
}

#[tokio::test]
async fn an_invitation_opens_the_app_with_this_relay() {
    let [a, ..] = phones().await;
    let relay = a.url.split("/rooms").next().unwrap();
    let open = |code: &str| a.http.get(format!("{relay}/join/{code}")).send();
    let page = open("ABCD2345").await.unwrap().text().await.unwrap();
    let port = relay.rsplit_once(':').unwrap().1;
    let link = format!("intent://join/ABCD2345?relay=http%3A%2F%2F127.0.0.1%3A{port}#Intent;");
    assert!(page.contains(&link), "{page}");
    assert_eq!(open("<script>").await.unwrap().status(), 404);
}
