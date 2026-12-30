//! Watching together: keeps the player in line with the party. The rules are those of MainActivity.kt on the phone,
//! from `joinParty` to `leaveParty`, so that both sides behave alike.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use ketchi_client::{Party, Status, Subtitles, Tick};
use ketchi_core::SubtitleFormat;

use crate::movie::{to_offer, PartnerMovie};

/// What to play.
pub enum Source {
    File(PathBuf),
    Partner(Arc<PartnerMovie>),
}

/// What the player is doing. Times are in milliseconds.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Now {
    pub position: i64,
    /// 0 while it isn't known.
    pub duration: i64,
    /// Whether it should play. While it loads, it still counts as playing.
    pub playing: bool,
    pub ready: bool,
    pub buffering: bool,
    pub ended: bool,
    /// Enough has arrived to go on for a while.
    pub enough: bool,
    pub failed: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Track {
    pub id: i64,
    /// Otherwise it is sound.
    pub subtitles: bool,
    pub name: String,
    pub chosen: bool,
}

/// How subtitles look, as on the phone.
#[derive(Clone, Copy, Debug, Default, PartialEq, serde::Serialize, serde::Deserialize)]
pub enum WordsLook {
    #[default]
    Soft,
    Cloud,
    Cream,
    Sky,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, serde::Serialize, serde::Deserialize)]
pub enum WordsSize {
    Small,
    #[default]
    Medium,
    Large,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum Fit {
    #[default]
    Fit,
    Crop,
    Stretch,
}

pub trait Player {
    /// Opens a movie and stays paused.
    fn open(&mut self, source: Source, at: i64);
    fn close(&mut self);
    fn set_playing(&mut self, playing: bool);
    fn seek(&mut self, to: i64);
    fn set_speed(&mut self, speed: f32);
    fn now(&mut self) -> Now;
    /// How the picture fills the window.
    fn set_fit(&mut self, _fit: Fit) {}
    /// How much wider than high the movie is, once that is known.
    fn shape(&mut self) -> Option<f32> {
        None
    }
    fn set_words(&mut self, _look: WordsLook, _size: WordsSize) {}
    fn add_subtitles(&mut self, _file: &Path) {}
    fn set_volume(&mut self, _volume: f64) {}
    fn tracks(&mut self) -> Vec<Track> {
        Vec::new()
    }
    fn choose_track(&mut self, _subtitles: bool, _id: Option<i64>) {}
}

/// A pause because the movie ran out, as on the phone.
const RAN_OUT: Duration = Duration::from_millis(700);
/// What a jump usually takes, until we have seen one.
const FIRST_JUMP: Duration = Duration::from_millis(250);
/// After a longer jump it's better to correct once more than to guess.
const LONGEST_JUMP: Duration = Duration::from_secs(3);
/// An older KetChi gets the messages it can't fetch itself this way, but not before it had time to say that it can.
const OLD_PARTNER: Duration = Duration::from_secs(20);

#[derive(Clone, Debug, PartialEq)]
pub enum What {
    Ours(PathBuf),
    /// Only the partner has the movie.
    Theirs,
}

/// Something to tell the viewer once.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum News {
    PartnerGone,
    Sharing,
    PartnerSubtitles,
    CannotOpen,
    RoomFull,
}

/// One visit to a party. It ends with `leave`.
pub struct Watch {
    party: Party,
    what: What,
    /// Where to begin.
    start: i64,
    opened: bool,
    in_step: bool,
    led_alone: bool,
    offered: Option<Arc<PartnerMovie>>,
    asked_to_share: bool,
    paused_to_load: bool,
    ran_out_at: Option<Instant>,
    jumping: Option<Instant>,
    /// How long the last jump took. A playing party moves on by as much during the next one.
    jump_takes: Duration,
    here_since: Option<Instant>,
    pub status: Status,
    pub now: Now,
    /// When `now` was true.
    pub seen: Instant,
    pub news: Vec<News>,
    /// What the partner said through the party, as a KetChi before 0.1.5 does.
    pub said: Vec<String>,
    folder: PathBuf,
}

pub struct Address<'a> {
    pub relay: &'a str,
    pub room: &'a str,
    pub client_id: &'a str,
}

fn is_alone(status: Status) -> bool {
    matches!(status, Status::Connecting | Status::WaitingForPartner)
}

impl Watch {
    /// `folder` is for the partner's subtitles.
    pub fn join(address: &Address, what: What, player: &mut dyn Player, at: i64, folder: &Path) -> Watch {
        let party = Party::join(address.relay, address.room, address.client_id);
        match &what {
            What::Ours(path) => {
                player.open(Source::File(path.clone()), at);
                if let Some((file, subtitles)) = subtitles_beside(path) {
                    player.add_subtitles(&file);
                    party.share_subtitles(subtitles);
                }
            }
            What::Theirs => party.ask_for_movie(),
        }
        Watch {
            party,
            what,
            start: at,
            opened: false,
            in_step: false,
            led_alone: false,
            offered: None,
            asked_to_share: false,
            paused_to_load: false,
            ran_out_at: None,
            jumping: None,
            jump_takes: FIRST_JUMP,
            here_since: None,
            status: Status::Connecting,
            now: Now { position: at, ..Default::default() },
            seen: Instant::now(),
            news: Vec::new(),
            said: Vec::new(),
            folder: folder.to_owned(),
        }
    }

    pub fn party(&self) -> &Party {
        &self.party
    }

    pub fn what(&self) -> &What {
        &self.what
    }

    fn streaming(&self) -> bool {
        self.what == What::Theirs
    }

    pub fn partner_is_here(&self) -> bool {
        !is_alone(self.status)
    }

    /// Both have paused until more of the movie is here.
    pub fn is_loading(&self) -> bool {
        self.paused_to_load || self.now.buffering
    }

    /// The partner streams our movie.
    pub fn shares(&self) -> bool {
        self.asked_to_share
    }

    /// They haven't sent the movie yet.
    pub fn waits_for_offer(&self) -> bool {
        self.streaming() && self.offered.is_none()
    }

    // ---- What the viewer does ----

    pub fn set_playing(&mut self, player: &mut dyn Player, playing: bool) {
        if !self.opened {
            return;
        }
        let now = player.now();
        let position = if playing && now.ended { 0 } else { now.position };
        if position != now.position {
            self.jump(player, position);
        }
        player.set_playing(playing);
        self.share(playing, position);
    }

    pub fn seek(&mut self, player: &mut dyn Player, to: i64) {
        if !self.opened {
            return;
        }
        let now = player.now();
        let to = to.clamp(0, now.duration);
        self.jump(player, to);
        self.share(now.playing, to);
    }

    /// Tells the party what this viewer just did.
    fn share(&mut self, playing: bool, position: i64) {
        self.paused_to_load = false;
        if !self.in_step {
            self.led_alone = true;
        }
        self.party.viewer_acted(playing, position);
    }

    fn jump(&mut self, player: &mut dyn Player, to: i64) {
        self.jumping = Some(Instant::now());
        player.seek(to);
    }

    // ---- About ten times a second ----

    pub fn follow(&mut self, player: &mut dyn Player) {
        let now = player.now();
        self.now = now;
        self.seen = Instant::now();
        if now.failed && (self.opened || !self.waits_for_offer()) {
            self.news.push(News::CannotOpen);
            return;
        }
        if now.ready {
            if let Some(began) = self.jumping.take() {
                self.jump_takes = began.elapsed().min(LONGEST_JUMP);
            }
            if !self.opened && now.duration > 0 {
                self.opened = true;
                self.party.opened(now.duration, now.position);
            }
        }

        let tick = self.party.tick(now.position, now.buffering);
        self.status = tick.status;
        if tick.status == Status::RoomFull {
            self.news.push(News::RoomFull);
            return;
        }
        let tick = self.join_or_lead(tick, &now);
        let playing = tick.playing.unwrap_or(now.playing);
        player.set_playing(playing);
        if let Some(to) = tick.seek {
            // At the end there is nothing more to jump to.
            if !(now.ended && to >= now.duration) {
                let ahead = if playing { self.jump_takes.as_millis() as i64 } else { 0 };
                self.jump(player, (to + ahead).min(now.duration));
            }
        }
        player.set_speed(tick.speed);

        if self.streaming() {
            self.open_partners_movie(player, if self.opened { now.position } else { self.start });
            self.wait_for_stream(&Now { playing, ..now });
        } else {
            self.share_movie();
        }
        self.said.extend(self.party.take_message());
        if self.opened {
            self.take_subtitles(player);
        }
        if self.partner_is_here() {
            self.here_since.get_or_insert_with(Instant::now);
        } else {
            self.here_since = None;
        }
    }

    /// Whoever is alone just watches. When the partner comes, they land where the movie is by then, and nothing stops
    /// for it. When the partner goes, the movie goes on too.
    fn join_or_lead(&mut self, tick: Tick, now: &Now) -> Tick {
        let nothing = Tick { playing: None, seek: None, speed: 1.0, status: tick.status };
        let both = tick.status == Status::Together;
        if both && !self.in_step {
            self.in_step = true;
            if self.led_alone && self.opened {
                self.led_alone = false;
                self.party.viewer_acted(now.playing, now.position);
                return nothing;
            }
        }
        if both || self.streaming() {
            return tick;
        }
        if self.in_step {
            self.in_step = false;
            self.led_alone = now.playing;
            if now.playing && tick.status == Status::WaitingForPartner {
                self.news.push(News::PartnerGone);
            }
        }
        nothing
    }

    /// Starts as soon as the partner lets us stream, and again if they change to another file.
    fn open_partners_movie(&mut self, player: &mut dyn Player, at: i64) {
        let Some(size) = self.party.offered_size() else { return };
        if self.offered.as_ref().is_some_and(|movie| movie.size == size) {
            return;
        }
        let movie = PartnerMovie::new(size, self.party.movie_reader());
        self.offered = Some(movie.clone());
        self.jumping = Some(Instant::now());
        player.open(Source::Partner(movie), at);
    }

    /// A streamed movie can run out on a slow connection. Pause for both until there's enough again; otherwise this
    /// computer would keep jumping ahead to catch up and miss scenes.
    fn wait_for_stream(&mut self, now: &Now) {
        if self.paused_to_load {
            if now.ready && !now.buffering && now.enough {
                self.paused_to_load = false;
                self.party.hold(true);
            }
        } else if self.opened && now.playing && now.buffering {
            if self.ran_out_at.get_or_insert_with(Instant::now).elapsed() > RAN_OUT {
                self.ran_out_at = None;
                self.paused_to_load = true;
                self.party.hold(false);
            }
        } else {
            self.ran_out_at = None;
        }
    }

    /// They don't have our movie and asked for it. They are the partner, so nobody has to say yes first.
    fn share_movie(&mut self) {
        let asks = self.party.partner_asks();
        if !asks {
            self.asked_to_share = false;
        } else if !self.asked_to_share {
            self.asked_to_share = true;
            let What::Ours(path) = &self.what else { return };
            if let Ok((size, read)) = to_offer(path) {
                self.party.offer_movie(size, read);
                self.news.push(News::Sharing);
            }
        }
    }

    /// Nothing the partner sends is used in the file's name except its format.
    fn take_subtitles(&mut self, player: &mut dyn Player) {
        let Some(subtitles) = self.party.take_subtitles() else { return };
        let file = self.folder.join(format!("partner.{}", subtitles.format.extension()));
        if std::fs::write(&file, subtitles.content).is_ok() {
            player.add_subtitles(&file);
            self.news.push(News::PartnerSubtitles);
        }
    }

    /// Whether the partner has been here long enough to know that their KetChi can't fetch messages itself.
    pub fn may_be_old(&mut self) -> bool {
        let long = self.here_since.is_some_and(|since| since.elapsed() > OLD_PARTNER);
        if long {
            // It shows only the newest message, so give each a moment.
            self.here_since = self.here_since.map(|since| since + Duration::from_secs(2));
        }
        long
    }

    /// Subtitles that the viewer chose. The partner gets them, too.
    pub fn use_subtitles(&self, player: &mut dyn Player, file: &Path) -> bool {
        let format = file.extension().and_then(|kind| SubtitleFormat::from_extension(kind.to_str()?));
        let small = file.metadata().is_ok_and(|about| about.len() <= ketchi_core::MAX_SUBTITLE_BYTES as u64);
        let (Some(format), true, Ok(content)) = (format, small, std::fs::read(file)) else { return false };
        player.add_subtitles(file);
        self.party.share_subtitles(Subtitles { format, content });
        true
    }

    pub fn leave(self, player: &mut dyn Player) {
        player.close();
        self.party.leave();
    }
}

/// The subtitles that belong to a movie, from its folder.
pub fn subtitles_beside(movie: &Path) -> Option<(PathBuf, Subtitles)> {
    let folder = movie.parent()?;
    let names = std::fs::read_dir(folder).ok()?.flatten();
    let names: Vec<String> = names.filter_map(|entry| entry.file_name().into_string().ok()).collect();
    let index = ketchi_core::pick_subtitles(movie.file_name()?.to_str()?, &names)?;
    let file = folder.join(&names[index]);
    let format = SubtitleFormat::from_extension(file.extension()?.to_str()?)?;
    if file.metadata().ok()?.len() > ketchi_core::MAX_SUBTITLE_BYTES as u64 {
        return None;
    }
    let content = std::fs::read(&file).ok()?;
    Some((file, Subtitles { format, content }))
}
