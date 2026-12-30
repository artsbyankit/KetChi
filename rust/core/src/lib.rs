//! What the relay and the phones agree on. All times are in milliseconds.

mod call;
mod chapters;
mod mend;
mod talk;

use serde::{Deserialize, Serialize};

pub use call::{Quality, QualityChooser, QUALITIES};
pub use chapters::{chapters, Chapter};
pub use talk::Talk;
pub use mend::{gaps, Gap};

/// How long the relay holds a poll open when nothing changes. Short enough to notice a phone that
/// vanished without closing its connection, as happens when it moves from Wi-Fi to mobile data.
pub const POLL_HOLD: std::time::Duration = std::time::Duration::from_secs(10);

/// A room as one member sees it.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    /// Goes up with every change, so older snapshots can be recognised.
    pub seq: i64,
    pub playing: bool,
    /// `None` until someone has opened a movie.
    pub position: Option<i64>,
    /// Relay time at which `position` was true.
    pub at: i64,
    /// Whether this member has opened the movie.
    pub ready: bool,
    pub partner_here: bool,
    pub partner_duration: Option<i64>,
    /// Subtitles the partner has shared, to be fetched separately.
    pub subtitles: Option<SubtitlesInfo>,
    /// This member asked to stream the movie from the partner's phone.
    pub asks: bool,
    pub partner_asks: bool,
    /// The size in bytes of the movie this member is streaming to the partner.
    pub offers: Option<u64>,
    pub partner_offers: Option<u64>,
    /// The last short message from the partner.
    pub partner_said: Option<Said>,
    /// A message that stays on both screens until either of them takes it down.
    #[serde(default)]
    pub pinned: Option<Pinned>,
    /// Different after every time the partner came in. 0 from a KetChi before 0.2.4.
    #[serde(default)]
    pub partner_joined: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Pinned {
    pub text: String,
    /// Whether this member put it there.
    pub mine: bool,
}

/// A short message, such as "Wait for me".
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Said {
    /// Different for every message, even if the words are the same.
    pub id: i64,
    pub text: String,
}

/// The longest message, in characters.
pub const MAX_SAID: usize = 100;

/// A message between the two phones about their video call. The relay doesn't look inside.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Signal {
    pub id: i64,
    pub text: String,
}

/// A server that helps two phones reach each other.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct IceServer {
    pub url: String,
    pub username: String,
    pub password: String,
}

/// A streamed movie travels in pieces of this many bytes.
pub const MOVIE_PIECE: usize = 512 * 1024;

/// A piece of the movie the partner needs next.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct WantedPiece {
    pub id: u64,
    pub from: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct SubtitlesInfo {
    pub version: i64,
    pub format: SubtitleFormat,
}

pub const MAX_SUBTITLE_BYTES: usize = 1024 * 1024;

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SubtitleFormat {
    Srt,
    Vtt,
    Ass,
    Ssa,
}

impl SubtitleFormat {
    pub fn extension(self) -> &'static str {
        match self {
            Self::Srt => "srt",
            Self::Vtt => "vtt",
            Self::Ass => "ass",
            Self::Ssa => "ssa",
        }
    }

    pub fn from_extension(extension: &str) -> Option<Self> {
        let all = [Self::Srt, Self::Vtt, Self::Ass, Self::Ssa];
        all.into_iter()
            .find(|format| format.extension().eq_ignore_ascii_case(extension))
    }
}

/// Picks the subtitles that belong to `movie` from the names of the files in its folder.
///
/// `Film.srt` is the best match for `Film.mkv`, then `Film.en.srt`. Subtitles with an unrelated
/// name are only used if they and the movie have the folder to themselves.
pub fn pick_subtitles(movie: &str, files: &[String]) -> Option<usize> {
    fn split(name: &str) -> (String, &str) {
        let (stem, extension) = name.rsplit_once('.').unwrap_or((name, ""));
        (stem.to_lowercase(), extension)
    }
    const VIDEO: [&str; 8] = ["mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "3gp"];

    let (movie, _) = split(movie);
    let subtitles: Vec<(usize, String)> = files
        .iter()
        .enumerate()
        .map(|(index, name)| (index, split(name)))
        .filter(|(_, (_, extension))| SubtitleFormat::from_extension(extension).is_some())
        .map(|(index, (stem, _))| (index, stem))
        .collect();
    let belongs = |stem: &str| {
        stem.strip_prefix(movie.as_str())
            .is_some_and(|rest| !rest.starts_with(char::is_alphanumeric))
    };
    let named = subtitles
        .iter()
        .filter(|(_, stem)| belongs(stem))
        .min_by_key(|(_, stem)| stem.len());
    if let Some((index, _)) = named {
        return Some(*index);
    }
    let videos = files
        .iter()
        .filter(|name| VIDEO.iter().any(|v| split(name).1.eq_ignore_ascii_case(v)));
    match subtitles.as_slice() {
        [(index, _)] if videos.count() == 1 => Some(*index),
        _ => None,
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "lowercase")]
pub enum Action {
    Ready {
        duration: i64,
        position: i64,
    },
    State {
        playing: bool,
        position: i64,
    },
    /// "I don't have the movie. Can I stream it from you?"
    Ask,
    /// "Yes." Comes with the file's size.
    Offer {
        size: u64,
    },
    Say {
        text: String,
    },
    /// Keeps a message on both screens, in place of the last one.
    Pin {
        text: String,
    },
    Unpin,
    Leave,
}

/// What one phone knows about its movie file. The names may differ, as copies are often renamed.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Movie {
    pub name: String,
    /// Made from the file's contents, so it is the same for every exact copy.
    pub fingerprint: String,
    /// The rest is `None` where the phone couldn't read it.
    pub duration: Option<i64>,
    pub height: Option<i32>,
    pub audio_tracks: Option<i32>,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Match {
    SameFile,
    /// Different copies, for example 720p and 1080p, but scenes should line up.
    SameLength,
    Different,
}

/// How far apart two movies may end and still count as the same cut.
pub const SAME_LENGTH_MS: i64 = 2_000;

impl Movie {
    pub fn compare(&self, other: &Movie) -> Match {
        if self.fingerprint == other.fingerprint {
            return Match::SameFile;
        }
        match (self.duration, other.duration) {
            (Some(a), Some(b)) if (a - b).abs() <= SAME_LENGTH_MS => Match::SameLength,
            _ => Match::Different,
        }
    }
}

/// One person getting ready for a movie date.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Planner {
    /// Their time zone, such as `Asia/Kolkata`, to show what the time will be for them.
    pub zone: String,
    /// `None` until the movie is on their phone.
    pub movie: Option<Movie>,
    /// They use KetChi in a browser, which can't send or receive a whole movie.
    #[serde(default)]
    pub web: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct PlanUpdate {
    pub me: Planner,
    /// A new date in ms since 1970, 0 to remove it, or `None` to leave it.
    pub date: Option<i64>,
    /// This phone already has the movie open.
    #[serde(default)]
    pub watching: bool,
    /// Only looks, without counting as online: KetChi is closed on this phone.
    #[serde(default)]
    pub peek: bool,
}

/// A movie date as one person sees it.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Plan {
    pub date: Option<i64>,
    pub partner: Option<Planner>,
    /// Whether the partner has KetChi open right now, and is in the movie already.
    #[serde(default)]
    pub online: bool,
    #[serde(default)]
    pub watching: bool,
}

/// How long someone counts as online after their phone was last heard. Phones report every ten
/// seconds, so one lost report doesn't matter.
pub const ONLINE_MS: i64 = 25_000;

#[derive(Serialize, Deserialize)]
pub struct Time {
    pub now: i64,
}

/// Where the movie should be at `relay_now`.
pub fn target_position(
    playing: bool,
    position: i64,
    at: i64,
    relay_now: i64,
    duration: i64,
) -> i64 {
    let target = if playing {
        position + (relay_now - at)
    } else {
        position
    };
    target.clamp(0, duration.max(0))
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Correction {
    Jump,
    Speed(f32),
}

/// Small drift is absorbed by a slight speed change, which is far less noticeable than a jump.
/// `correcting` says whether the speed is already changed: once started, a correction carries on
/// until the drift is almost gone, so the speed doesn't flicker on and off around one limit.
pub fn correction(playing: bool, correcting: bool, actual: i64, target: i64) -> Correction {
    let ahead = actual - target;
    let drift = ahead.abs();
    if drift > if playing { 1_000 } else { 40 } {
        return Correction::Jump;
    }
    if !playing || drift <= if correcting { 20 } else { 80 } {
        return Correction::Speed(1.0);
    }
    let change = if drift > 250 { 0.05 } else { 0.02 };
    Correction::Speed(if ahead > 0 {
        1.0 - change
    } else {
        1.0 + change
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn subtitles_are_matched_by_name() {
        let pick = |files: &[&str]| {
            let files: Vec<String> = files.iter().map(|name| name.to_string()).collect();
            pick_subtitles("Up.2009.mkv", &files).map(|index| files[index].clone())
        };
        assert_eq!(
            pick(&["Up.2009.en.srt", "up.2009.SRT", "Up.2009.mkv"]).as_deref(),
            Some("up.2009.SRT")
        );
        assert_eq!(
            pick(&["Up.2009.mkv", "Up.2009.en.srt", "Heat.srt"]).as_deref(),
            Some("Up.2009.en.srt")
        );
        assert_eq!(
            pick(&["Up.2009.mkv", "english.srt"]).as_deref(),
            Some("english.srt")
        );
        assert_eq!(pick(&["Up.2009.mkv", "Heat.mkv", "Heat.srt"]), None);
        assert_eq!(pick(&["Up.2009.mkv", "a.srt", "b.srt"]), None);
        assert_eq!(pick(&["Up.2009.mkv", "Up.20091.srt", "Heat.mkv"]), None);
        assert_eq!(pick(&["Up.2009.mkv", "Up.2009.jpg"]), None);
    }

    #[test]
    fn target_follows_the_clock_only_while_playing() {
        assert_eq!(target_position(true, 10_000, 1_000, 3_500, 60_000), 12_500);
        assert_eq!(target_position(false, 10_000, 1_000, 3_500, 60_000), 10_000);
        assert_eq!(target_position(true, 59_000, 0, 5_000, 60_000), 60_000);
    }

    #[test]
    fn small_drift_changes_speed_and_large_drift_jumps() {
        assert_eq!(
            correction(true, false, 10_050, 10_000),
            Correction::Speed(1.0)
        );
        assert_eq!(
            correction(true, false, 10_100, 10_000),
            Correction::Speed(0.98)
        );
        assert_eq!(
            correction(true, false, 9_700, 10_000),
            Correction::Speed(1.05)
        );
        assert_eq!(correction(true, false, 5_000, 10_000), Correction::Jump);
        assert_eq!(correction(false, false, 9_900, 10_000), Correction::Jump);
    }

    #[test]
    fn a_correction_carries_on_until_the_drift_is_almost_gone() {
        assert_eq!(
            correction(true, true, 10_050, 10_000),
            Correction::Speed(0.98)
        );
        assert_eq!(
            correction(true, true, 10_015, 10_000),
            Correction::Speed(1.0)
        );
        assert_eq!(
            correction(false, true, 10_030, 10_000),
            Correction::Speed(1.0)
        );
    }

    #[test]
    fn movies_are_matched_by_contents_then_length() {
        let movie = |name: &str, fingerprint: &str, duration| Movie {
            name: name.into(),
            fingerprint: fingerprint.into(),
            duration,
            height: None,
            audio_tracks: None,
        };
        let ours = movie("Up.mkv", "a", Some(5_760_000));
        assert_eq!(
            ours.compare(&movie("Copy of Up (1).mkv", "a", None)),
            Match::SameFile
        );
        assert_eq!(
            ours.compare(&movie("Up.mkv", "b", Some(5_761_000))),
            Match::SameLength
        );
        assert_eq!(
            ours.compare(&movie("Up.mkv", "b", Some(5_900_000))),
            Match::Different
        );
        assert_eq!(ours.compare(&movie("Up.mkv", "b", None)), Match::Different);
    }
}
