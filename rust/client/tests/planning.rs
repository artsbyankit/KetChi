//! Two people prepare for a movie date, not necessarily at the same time.

use std::sync::Arc;
use std::time::Duration;

use ketchi_client::{update_plan, PlanError};
use ketchi_core::{Match, Movie, Plan, PlanUpdate, Planner};
use ketchi_relay::Plans;

const CODE: &str = "ABCD2345";

async fn start(plans: Arc<Plans>) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let app = ketchi_relay::app(ketchi_core::POLL_HOLD, Duration::from_secs(1), plans);
    tokio::spawn(async move { axum::serve(listener, app).await });
    url
}

fn person(zone: &str, movie: Option<&str>) -> Planner {
    Planner {
        zone: zone.into(),
        movie: movie.map(|name| Movie {
            name: name.into(),
            fingerprint: "same".into(),
            duration: Some(5_760_000),
            height: Some(1080),
            audio_tracks: Some(2),
        }),
    }
}

async fn send(url: &str, n: u8, me: Planner, date: Option<i64>) -> Result<Plan, PlanError> {
    let (url, id) = (
        url.to_owned(),
        format!("00000000-0000-4000-8000-00000000000{n}"),
    );
    let update = PlanUpdate {
        me,
        date,
        watching: n == 2,
    };
    tokio::task::spawn_blocking(move || update_plan(&url, CODE, &id, &update))
        .await
        .unwrap()
}

#[tokio::test(flavor = "multi_thread")]
async fn each_sees_when_the_other_is_ready() {
    let url = start(Arc::default()).await;
    let date = 1_798_800_000_000;
    let alone = send(&url, 1, person("Asia/Kolkata", Some("Up.mkv")), Some(date)).await;
    assert_eq!(
        alone,
        Ok(Plan {
            date: Some(date),
            partner: None,
            online: false,
            watching: false,
        })
    );

    // The partner opens the app later, still downloading.
    let plan = send(&url, 2, person("Europe/Paris", None), None)
        .await
        .unwrap();
    assert_eq!(plan.date, Some(date));
    let theirs = plan.partner.unwrap().movie.unwrap();

    let ours = person("Europe/Paris", Some("Copy of Up (1).mkv"));
    assert_eq!(
        ours.movie.as_ref().unwrap().compare(&theirs),
        Match::SameFile
    );
    send(&url, 2, ours.clone(), None).await.unwrap();
    let plan = send(&url, 1, person("Asia/Kolkata", Some("Up.mkv")), Some(0)).await;
    assert_eq!(
        plan,
        Ok(Plan {
            date: None,
            partner: Some(ours),
            // The other phone has only just reported.
            online: true,
            watching: true,
        })
    );

    let stranger = send(&url, 3, person("UTC", None), None).await;
    assert_eq!(stranger, Err(PlanError::Full));
    let nobody = send("http://127.0.0.1:1", 1, person("UTC", None), None).await;
    assert_eq!(nobody, Err(PlanError::Offline));
}

#[tokio::test(flavor = "multi_thread")]
async fn a_plan_survives_a_relay_restart() {
    let folder = std::env::temp_dir().join(format!("ketchi-plans-{}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    let file = folder.join("plans.json");

    let url = start(Plans::kept_in(file.clone()).unwrap()).await;
    let ours = person("Asia/Kolkata", Some("Up.mkv"));
    send(&url, 1, ours.clone(), Some(1_798_800_000_000))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;

    let url = start(Plans::kept_in(file).unwrap()).await;
    let plan = send(&url, 2, person("Europe/Paris", None), None)
        .await
        .unwrap();
    assert_eq!(plan.date, Some(1_798_800_000_000));
    assert_eq!(plan.partner, Some(ours));
    std::fs::remove_dir_all(folder).unwrap();
}
