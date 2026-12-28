//! Movie dates, kept while both people are away and, given a file, across restarts.

use std::collections::HashMap;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use axum::extract::{self, State};
use axum::http::StatusCode;
use axum::Json;
use ketchi_core::{Plan, PlanUpdate, Planner, ONLINE_MS};
use serde::{Deserialize, Serialize};

use crate::{check_address, now, Failure};

const MAX_PLANS: usize = 10_000;
const FORGET_AFTER_MS: i64 = 30 * 24 * 60 * 60 * 1000;
const SAVE_EVERY: Duration = Duration::from_secs(2);

#[derive(Default, Serialize, Deserialize)]
struct Entry {
    date: Option<i64>,
    people: HashMap<String, Planner>,
    /// When someone last looked at or changed this plan.
    used: i64,
    /// When each phone last reported, and whether it was in the movie. Not worth keeping in a file.
    #[serde(skip)]
    seen: HashMap<String, (i64, bool)>,
}

impl Entry {
    fn last_needed(&self) -> i64 {
        self.used.max(self.date.unwrap_or(0))
    }
}

#[derive(Default)]
struct Kept {
    plans: HashMap<String, Entry>,
    unsaved: bool,
}

#[derive(Default)]
pub struct Plans(Mutex<Kept>);

impl Plans {
    /// Reads the plans from `file` and writes them back whenever they change.
    pub fn kept_in(file: PathBuf) -> io::Result<Arc<Plans>> {
        let plans = match std::fs::read(&file) {
            Ok(json) => serde_json::from_slice(&json)?,
            Err(error) if error.kind() == io::ErrorKind::NotFound => HashMap::new(),
            Err(error) => return Err(error),
        };
        let kept = Arc::new(Plans(Mutex::new(Kept {
            plans,
            unsaved: false,
        })));
        let saved = kept.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(SAVE_EVERY).await;
                if let Err(error) = saved.save(&file) {
                    eprintln!("Could not save the plans: {error}");
                    saved.lock().unsaved = true;
                }
            }
        });
        Ok(kept)
    }

    fn lock(&self) -> MutexGuard<'_, Kept> {
        self.0.lock().unwrap()
    }

    fn save(&self, file: &Path) -> io::Result<()> {
        let json = {
            let mut state = self.lock();
            if !state.unsaved {
                return Ok(());
            }
            state.unsaved = false;
            serde_json::to_vec(&state.plans)?
        };
        // Replacing the file in one step means a crash can't leave half of it.
        let new = file.with_extension("new");
        std::fs::write(&new, json)?;
        std::fs::rename(new, file)
    }
}

/// Makes room for one more plan.
fn tidy(plans: &mut HashMap<String, Entry>) {
    let oldest = now() - FORGET_AFTER_MS;
    plans.retain(|_, plan| plan.last_needed() > oldest);
    if plans.len() >= MAX_PLANS {
        let least_needed = plans.iter().min_by_key(|(_, plan)| plan.last_needed());
        if let Some(code) = least_needed.map(|(code, _)| code.clone()) {
            plans.remove(&code);
        }
    }
}

pub async fn update(
    State(plans): State<Arc<Plans>>,
    extract::Path((code, id)): extract::Path<(String, String)>,
    Json(PlanUpdate {
        me,
        date,
        watching,
        peek,
    }): Json<PlanUpdate>,
) -> Result<Json<Plan>, Failure> {
    check_address(&code, &id)?;
    if date.is_some_and(|date| !(0..=now() + 10 * 365 * 24 * 60 * 60 * 1000).contains(&date)) {
        return Err((StatusCode::BAD_REQUEST, "impossible date"));
    }
    let mut state = plans.lock();
    if !state.plans.contains_key(&code) {
        tidy(&mut state.plans);
    }
    let plan = state.plans.entry(code).or_default();
    if !plan.people.contains_key(&id) && plan.people.len() >= 2 {
        return Err((StatusCode::CONFLICT, "plan full"));
    }
    plan.used = now();
    let mut changed = false;
    if let Some(date) = date {
        plan.date = Some(date).filter(|date| *date > 0);
        changed = true;
    }
    if !peek && plan.people.get(&id) != Some(&me) {
        plan.people.insert(id.clone(), me);
        changed = true;
    }
    if !peek {
        plan.seen.insert(id.clone(), (now(), watching));
    }
    let partner = plan.people.iter().find(|(key, _)| **key != id);
    let seen = partner.and_then(|(key, _)| plan.seen.get(key));
    let seen = seen.filter(|(at, _)| now() - at < ONLINE_MS);
    let view = Plan {
        date: plan.date,
        online: seen.is_some(),
        watching: seen.is_some_and(|(_, watching)| *watching),
        partner: partner.map(|(_, partner)| partner.clone()),
    };
    state.unsaved |= changed;
    Ok(Json(view))
}
