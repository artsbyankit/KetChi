//! Tells the partner which movie we have and that we are here, and finds out the same about them.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use ketchi_client::{fingerprint, update_plan, PlanError};
use ketchi_core::{Match, Movie, Plan, PlanUpdate, Planner as Person};

use crate::mpv;
use crate::post::Place;

/// The phone does it as often, and counts as gone after 25 seconds.
const EVERY: Duration = Duration::from_secs(10);

#[derive(Clone, Default, PartialEq)]
struct Ours {
    place: Option<Place>,
    movie: Option<Movie>,
    watching: bool,
    /// A new movie date in ms since 1970, or 0 to remove it, until the partner's side knows it.
    date: Option<i64>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub enum Known {
    #[default]
    Nothing,
    Offline,
    Full,
    Plan(Plan),
}

#[derive(Default)]
pub struct Planner {
    ours: Mutex<Ours>,
    known: Mutex<Known>,
    /// The file that is being read, so that an earlier one can't come in late.
    reading: Mutex<Option<PathBuf>>,
    stopped: AtomicBool,
}

/// Everything the partner needs to know about our copy. This takes a moment.
pub fn read_movie(path: &Path) -> std::io::Result<Movie> {
    let fingerprint = fingerprint(std::fs::File::open(path)?)?;
    let about = mpv::look_into(path);
    let name = path.file_name().map(|name| name.to_string_lossy().chars().take(200).collect());
    Ok(Movie {
        name: name.unwrap_or_default(),
        fingerprint,
        duration: about.as_ref().and_then(|about| about.duration),
        height: about.as_ref().and_then(|about| about.height),
        audio_tracks: about.map(|about| about.audio_tracks),
    })
}

impl Planner {
    pub fn start() -> Arc<Planner> {
        let planner = Arc::new(Planner::default());
        let own = planner.clone();
        std::thread::spawn(move || {
            let mut sent: Option<(Ours, Instant)> = None;
            while !own.stopped.load(Ordering::Relaxed) {
                std::thread::sleep(Duration::from_millis(250));
                let ours = own.ours.lock().unwrap().clone();
                if sent.as_ref().is_some_and(|(last, at)| *last == ours && at.elapsed() < EVERY) {
                    continue;
                }
                let known = match &ours.place {
                    Some(place) => ask(place, &ours),
                    None => Known::Nothing,
                };
                if matches!(known, Known::Plan(_)) {
                    let mut now = own.ours.lock().unwrap();
                    if now.date == ours.date {
                        now.date = None;
                    }
                }
                *own.known.lock().unwrap() = known;
                sent = Some((ours, Instant::now()));
            }
        });
        planner
    }

    pub fn stop(&self) {
        self.stopped.store(true, Ordering::Relaxed);
    }

    pub fn known(&self) -> Known {
        self.known.lock().unwrap().clone()
    }

    pub fn movie(&self) -> Option<Movie> {
        self.ours.lock().unwrap().movie.clone()
    }

    /// The same file, the same length, or something else.
    pub fn matching(&self) -> Option<Match> {
        let ours = self.movie()?;
        match &*self.known.lock().unwrap() {
            Known::Plan(plan) => Some(ours.compare(plan.partner.as_ref()?.movie.as_ref()?)),
            _ => None,
        }
    }

    pub fn set_place(&self, place: Option<Place>) {
        self.ours.lock().unwrap().place = place;
    }

    pub fn set_date(&self, date: i64) {
        self.ours.lock().unwrap().date = Some(date);
    }

    pub fn set_watching(&self, watching: bool) {
        self.ours.lock().unwrap().watching = watching;
    }

    pub fn set_movie(self: &Arc<Self>, path: Option<PathBuf>) {
        *self.reading.lock().unwrap() = path.clone();
        self.ours.lock().unwrap().movie = None;
        let Some(path) = path else { return };
        let own = self.clone();
        std::thread::spawn(move || {
            let movie = read_movie(&path).ok();
            let reading = own.reading.lock().unwrap();
            if reading.as_ref() == Some(&path) {
                own.ours.lock().unwrap().movie = movie;
            }
        });
    }
}

fn ask(place: &Place, ours: &Ours) -> Known {
    let update = PlanUpdate {
        me: Person {
            zone: iana_time_zone::get_timezone().unwrap_or_else(|_| "UTC".into()),
            movie: ours.movie.clone(),
            web: false,
        },
        date: ours.date,
        watching: ours.watching,
        peek: false,
    };
    match update_plan(&place.address, &place.room, &place.client_id, &update) {
        Ok(plan) => Known::Plan(plan),
        Err(PlanError::Full) => Known::Full,
        Err(PlanError::Offline) => Known::Offline,
    }
}
