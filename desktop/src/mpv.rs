//! The mpv player engine. It is found when KetChi starts, not when it is built, so KetChi builds on any computer.

use std::collections::HashMap;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::path::{Path, PathBuf};
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use libloading::Library;

use crate::movie::{PartnerMovie, Reading};
use crate::watch::{Fit, Now, Player, Source, Track, WordsLook, WordsSize};

type Handle = *mut c_void;

#[repr(C)]
struct Event {
    id: c_int,
    error: c_int,
    userdata: u64,
    data: *mut c_void,
}

#[repr(C)]
struct EndFile {
    reason: c_int,
    error: c_int,
}

#[repr(C)]
struct StreamInfo {
    cookie: *mut c_void,
    read: Option<unsafe extern "C" fn(*mut c_void, *mut c_char, u64) -> i64>,
    seek: Option<unsafe extern "C" fn(*mut c_void, i64) -> i64>,
    size: Option<unsafe extern "C" fn(*mut c_void) -> i64>,
    close: Option<unsafe extern "C" fn(*mut c_void)>,
    cancel: Option<unsafe extern "C" fn(*mut c_void)>,
}

type OpenStream = unsafe extern "C" fn(*mut c_void, *mut c_char, *mut StreamInfo) -> c_int;

#[repr(C)]
struct Param {
    kind: c_int,
    data: *mut c_void,
}

type FindGl = unsafe extern "C" fn(*mut c_void, *const c_char) -> *mut c_void;

#[repr(C)]
struct GlInit {
    find: FindGl,
    context: *mut c_void,
}

#[repr(C)]
struct GlFbo {
    fbo: c_int,
    width: c_int,
    height: c_int,
    format: c_int,
}

const START_FILE: c_int = 6;
const END_FILE: c_int = 7;
const FILE_LOADED: c_int = 8;
const PLAYBACK_RESTART: c_int = 21;
const ENDED_BY_ERROR: c_int = 4;
const LOADING_FAILED: c_int = -13;

macro_rules! functions {
    ($($name:ident: fn($($arg:ty),*) $(-> $back:ty)?;)*) => {
        struct Functions { $($name: unsafe extern "C" fn($($arg),*) $(-> $back)?,)* }
        impl Functions {
            /// # Safety
            /// `library` must be mpv, and must stay loaded.
            unsafe fn find(library: &Library) -> Result<Functions, libloading::Error> {
                Ok(Functions { $($name: *library.get(concat!("mpv_", stringify!($name), "\0").as_bytes())?,)* })
            }
        }
    };
}

functions! {
    client_api_version: fn() -> std::ffi::c_ulong;
    create: fn() -> Handle;
    initialize: fn(Handle) -> c_int;
    terminate_destroy: fn(Handle);
    set_option_string: fn(Handle, *const c_char, *const c_char) -> c_int;
    set_property_string: fn(Handle, *const c_char, *const c_char) -> c_int;
    get_property_string: fn(Handle, *const c_char) -> *mut c_char;
    free: fn(*mut c_void);
    command: fn(Handle, *const *const c_char) -> c_int;
    wait_event: fn(Handle, f64) -> *mut Event;
    stream_cb_add_ro: fn(Handle, *const c_char, *mut c_void, OpenStream) -> c_int;
    render_context_create: fn(*mut *mut c_void, Handle, *mut Param) -> c_int;
    render_context_set_update_callback: fn(*mut c_void, Option<unsafe extern "C" fn(*mut c_void)>, *mut c_void);
    render_context_update: fn(*mut c_void) -> u64;
    render_context_render: fn(*mut c_void, *mut Param) -> c_int;
    render_context_free: fn(*mut c_void);
}

/// Next to KetChi first, then where people usually have it.
fn places() -> Vec<PathBuf> {
    let name = if cfg!(windows) {
        "libmpv-2.dll"
    } else if cfg!(target_os = "macos") {
        "libmpv.2.dylib"
    } else {
        "libmpv.so.2"
    };
    let mut places = Vec::new();
    if let Some(chosen) = std::env::var_os("KETCHI_MPV") {
        places.push(PathBuf::from(chosen));
    }
    if let Some(own) = std::env::current_exe().ok().as_deref().and_then(Path::parent) {
        places.push(own.join(name));
        places.push(own.join("../Frameworks").join(name));
        places.push(own.join("../lib/ketchi").join(name));
    }
    if cfg!(target_os = "macos") {
        for folder in ["/opt/homebrew/lib", "/usr/local/lib", "/opt/local/lib", "/Applications/IINA.app/Contents/Frameworks"] {
            places.push(Path::new(folder).join(name));
        }
    }
    places.retain(|place| place.exists());
    if cfg!(target_os = "linux") {
        places.push(name.into()); // the system knows where
    }
    places
}

fn functions() -> Result<&'static Functions, String> {
    static FOUND: OnceLock<Result<Functions, String>> = OnceLock::new();
    FOUND
        .get_or_init(|| {
            let mut problem = "The mpv player engine isn't on this computer.".to_owned();
            for place in places() {
                // SAFETY: it is mpv, whose start-up code is harmless. It is never unloaded.
                let found = unsafe {
                    Library::new(&place).and_then(|library| {
                        let functions = Functions::find(&library)?;
                        std::mem::forget(library);
                        Ok(functions)
                    })
                };
                match found {
                    // The first number has to be 2, or its functions work differently.
                    Ok(functions) if unsafe { (functions.client_api_version)() } >> 16 == 2 => return Ok(functions),
                    Ok(_) => problem = format!("{} is another version of mpv.", place.display()),
                    Err(error) => problem = format!("{} doesn't work: {error}", place.display()),
                }
            }
            Err(problem)
        })
        .as_ref()
        .map_err(Clone::clone)
}

fn text(value: &str) -> CString {
    CString::new(value.replace('\0', "")).expect("there is no zero in it")
}

/// One player. mpv allows calls from every thread.
struct Mpv {
    f: &'static Functions,
    handle: Handle,
}

// SAFETY: mpv's client functions are safe to call from any thread. Only `wait_event` belongs to one at a time, and only
// `Engine`, which can't be shared, calls it.
unsafe impl Send for Mpv {}
unsafe impl Sync for Mpv {}

impl Mpv {
    fn new(options: &[(&str, &str)]) -> Result<Mpv, String> {
        let f = functions()?;
        let handle = unsafe { (f.create)() };
        if handle.is_null() {
            return Err("mpv didn't start.".into());
        }
        let mpv = Mpv { f, handle };
        // The viewer's own mpv settings and scripts stay out of this. A movie from somebody else must not open other files.
        let always = [
            ("config", "no"),
            ("load-scripts", "no"),
            ("ytdl", "no"),
            ("access-references", "no"),
            ("autoload-files", "no"),
            ("load-unsafe-playlists", "no"),
            ("ordered-chapters", "no"),
            ("resume-playback", "no"),
            ("input-default-bindings", "no"),
            ("input-vo-keyboard", "no"),
            ("osc", "no"),
            ("osd-level", "0"),
            ("terminal", "no"),
            ("idle", "yes"),
            ("pause", "yes"),
            ("keep-open", "yes"),
            ("keep-open-pause", "no"),
            ("hr-seek", "yes"),
        ];
        for (name, value) in always.iter().chain(options) {
            // An older or newer mpv may not know one of them.
            unsafe { (f.set_option_string)(handle, text(name).as_ptr(), text(value).as_ptr()) };
        }
        match unsafe { (f.initialize)(handle) } {
            0.. => Ok(mpv),
            error => Err(format!("mpv didn't start (error {error}).")),
        }
    }

    fn set(&self, name: &str, value: &str) -> bool {
        unsafe { (self.f.set_property_string)(self.handle, text(name).as_ptr(), text(value).as_ptr()) >= 0 }
    }

    fn get(&self, name: &str) -> Option<String> {
        unsafe {
            let value = (self.f.get_property_string)(self.handle, text(name).as_ptr());
            if value.is_null() {
                return None;
            }
            let copy = CStr::from_ptr(value).to_string_lossy().into_owned();
            (self.f.free)(value.cast());
            Some(copy)
        }
    }

    fn is(&self, name: &str) -> bool {
        self.get(name).as_deref() == Some("yes")
    }

    /// A time in milliseconds.
    fn ms(&self, name: &str) -> Option<i64> {
        self.get(name)?.parse::<f64>().ok().map(|seconds| (seconds * 1_000.0).round() as i64)
    }

    fn command(&self, words: &[&str]) -> bool {
        let words: Vec<CString> = words.iter().map(|word| text(word)).collect();
        let mut pointers: Vec<*const c_char> = words.iter().map(|word| word.as_ptr()).collect();
        pointers.push(null());
        unsafe { (self.f.command)(self.handle, pointers.as_ptr()) >= 0 }
    }

    /// The next thing that happened: what, and whether a file ended with an error.
    fn event(&self, wait: f64) -> Option<(c_int, bool)> {
        unsafe {
            let event = &*(self.f.wait_event)(self.handle, wait);
            let failed = event.id == END_FILE && !event.data.is_null() && {
                (*event.data.cast::<EndFile>()).reason == ENDED_BY_ERROR
            };
            (event.id != 0).then_some((event.id, failed))
        }
    }
}

impl Drop for Mpv {
    fn drop(&mut self) {
        unsafe { (self.f.terminate_destroy)(self.handle) };
    }
}

// ---- The partner's movie, as mpv reads it ----

/// Movies that a player may open, by the number in their address. mpv can ask at any time, so they aren't tied to a player.
static STREAMS: Mutex<Option<HashMap<u64, Arc<PartnerMovie>>>> = Mutex::new(None);
static NEXT_STREAM: AtomicU64 = AtomicU64::new(1);

unsafe extern "C" fn open_stream(_: *mut c_void, address: *mut c_char, info: *mut StreamInfo) -> c_int {
    let address = CStr::from_ptr(address).to_string_lossy();
    let number = address.strip_prefix("ketchi://").and_then(|number| number.parse::<u64>().ok());
    let streams = STREAMS.lock().unwrap();
    let Some(movie) = number.and_then(|number| streams.as_ref()?.get(&number)) else {
        return LOADING_FAILED;
    };
    let stream = Stream { reading: Mutex::new(Reading::new(movie.clone())), cancelled: AtomicBool::new(false) };
    *info = StreamInfo {
        cookie: Box::into_raw(Box::new(stream)).cast(),
        read: Some(read_stream),
        seek: Some(seek_stream),
        size: Some(size_of_stream),
        close: Some(close_stream),
        cancel: Some(cancel_stream),
    };
    0
}

struct Stream {
    reading: Mutex<Reading>,
    /// Set from another thread while a read waits.
    cancelled: AtomicBool,
}

unsafe extern "C" fn read_stream(stream: *mut c_void, into: *mut c_char, length: u64) -> i64 {
    let stream = &*stream.cast::<Stream>();
    // mpv doesn't promise that there is anything in it yet.
    let mut content = vec![0; (length as usize).min(1024 * 1024)];
    let count = stream.reading.lock().unwrap().read(&mut content, &stream.cancelled);
    let Some(count) = count else { return -1 };
    std::ptr::copy_nonoverlapping(content.as_ptr(), into.cast::<u8>(), count);
    count as i64
}

unsafe extern "C" fn seek_stream(stream: *mut c_void, to: i64) -> i64 {
    (*stream.cast::<Stream>()).reading.lock().unwrap().seek(to.max(0) as u64);
    to
}

unsafe extern "C" fn size_of_stream(stream: *mut c_void) -> i64 {
    (*stream.cast::<Stream>()).reading.lock().unwrap().size() as i64
}

unsafe extern "C" fn close_stream(stream: *mut c_void) {
    drop(Box::from_raw(stream.cast::<Stream>()));
}

unsafe extern "C" fn cancel_stream(stream: *mut c_void) {
    (*stream.cast::<Stream>()).cancelled.store(true, Ordering::Relaxed);
}

// ---- The player ----

pub struct Engine {
    mpv: Arc<Mpv>,
    /// Belongs to `partner`.
    stream: Option<u64>,
    partner: Option<Arc<PartnerMovie>>,
    /// The events are about the file that was opened last.
    current: bool,
    loaded: bool,
    failed: bool,
    playing: bool,
    speed: f32,
    /// Where we jumped. A paused movie shows the first picture after it, which is up to 42 ms later, and jumping again
    /// wouldn't get any closer.
    target: Option<i64>,
    seeking: Option<Instant>,
}

/// Sound is on, unless `KETCHI_SILENT` is set, for trying things at night. The tests never make any.
fn sound(shows: bool) -> (&'static str, &'static str) {
    if !shows || std::env::var_os("KETCHI_SILENT").is_some() {
        ("ao", "null")
    } else {
        ("audio-client-name", "KetChi")
    }
}

impl Engine {
    /// `shows` is false for the tests, which have no window.
    pub fn new(shows: bool) -> Result<Engine, String> {
        let mpv = Mpv::new(&[
            ("vo", if shows { "libmpv" } else { "null" }),
            ("hwdec", "auto-safe"),
            ("demuxer-max-bytes", "256MiB"),
            ("cache-pause-wait", "1"),
            sound(shows),
        ])?;
        let added = unsafe { (mpv.f.stream_cb_add_ro)(mpv.handle, c"ketchi".as_ptr(), null_mut(), open_stream) };
        if added < 0 {
            return Err(format!("mpv can't stream (error {added})."));
        }
        Ok(Engine {
            mpv: Arc::new(mpv),
            stream: None,
            partner: None,
            current: false,
            loaded: false,
            failed: false,
            playing: false,
            speed: 1.0,
            target: None,
            seeking: None,
        })
    }

    /// For the window. Only one, and it has to be closed before the engine.
    pub fn picture(&self, find: &dyn Fn(&CStr) -> *const c_void, wake: impl Fn() + Send + Sync + 'static) -> Result<Picture, String> {
        Picture::new(self.mpv.clone(), find, Box::new(wake))
    }

    fn listen(&mut self) {
        while let Some((event, failed)) = self.mpv.event(0.0) {
            match event {
                START_FILE => self.current = true,
                _ if !self.current => {}
                FILE_LOADED => self.loaded = true,
                PLAYBACK_RESTART => self.seeking = None,
                END_FILE if failed => {
                    self.failed = true;
                    self.current = false;
                }
                _ => {}
            }
        }
    }

    fn drop_stream(&mut self) {
        if let Some(partner) = self.partner.take() {
            partner.close();
        }
        if let (Some(number), Some(streams)) = (self.stream.take(), STREAMS.lock().unwrap().as_mut()) {
            streams.remove(&number);
        }
    }
}

impl Player for Engine {
    fn open(&mut self, source: Source, at: i64) {
        self.close();
        self.listen(); // whatever still comes from the last one
        self.playing = false;
        self.speed = 1.0;
        self.target = Some(at);
        self.seeking = Some(Instant::now());
        self.mpv.set("pause", "yes");
        self.mpv.set("speed", "1");
        self.mpv.set("start", &format!("{:.3}", at as f64 / 1_000.0));
        let address = match source {
            Source::File(path) => {
                self.mpv.set("cache", "auto");
                path.to_string_lossy().into_owned()
            }
            Source::Partner(movie) => {
                self.mpv.set("cache", "yes");
                let number = NEXT_STREAM.fetch_add(1, Ordering::Relaxed);
                STREAMS.lock().unwrap().get_or_insert_default().insert(number, movie.clone());
                self.stream = Some(number);
                self.partner = Some(movie);
                format!("ketchi://{number}")
            }
        };
        self.failed = !self.mpv.command(&["loadfile", &address]);
    }

    fn close(&mut self) {
        self.drop_stream(); // first, or mpv would wait for the rest of it
        self.mpv.command(&["stop"]);
        self.listen();
        self.current = false;
        self.loaded = false;
        self.failed = false;
        self.target = None;
        self.seeking = None;
    }

    fn set_playing(&mut self, playing: bool) {
        if self.playing != playing {
            self.playing = playing;
            self.mpv.set("pause", if playing { "no" } else { "yes" });
        }
    }

    fn seek(&mut self, to: i64) {
        self.listen();
        self.target = Some(to);
        self.seeking = Some(Instant::now());
        self.mpv.command(&["seek", &format!("{:.3}", to as f64 / 1_000.0), "absolute+exact"]);
    }

    fn set_speed(&mut self, speed: f32) {
        if self.speed != speed {
            self.speed = speed;
            self.mpv.set("speed", &format!("{speed:.3}"));
        }
    }

    fn now(&mut self) -> Now {
        self.listen();
        let duration = self.mpv.ms("duration").filter(|_| self.loaded).unwrap_or(0);
        let ended = self.loaded && self.seeking.is_none() && self.mpv.is("eof-reached");
        if self.playing && self.seeking.is_none() {
            self.target = None;
        }
        let position = if ended {
            duration
        } else {
            let here = || self.mpv.ms("time-pos/full").or_else(|| self.mpv.ms("time-pos")).unwrap_or(0);
            self.target.unwrap_or_else(here)
        };
        Now {
            position: position.max(0),
            duration,
            playing: self.playing,
            ready: self.loaded && self.seeking.is_none(),
            buffering: self.seeking.is_some() || self.mpv.is("paused-for-cache"),
            ended,
            enough: self.mpv.is("demuxer-cache-idle") || self.mpv.ms("demuxer-cache-duration").unwrap_or(0) > 10_000,
            failed: self.failed,
        }
    }

    fn set_fit(&mut self, fit: Fit) {
        self.mpv.set("panscan", if fit == Fit::Crop { "1" } else { "0" });
        self.mpv.set("keepaspect", if fit == Fit::Stretch { "no" } else { "yes" });
    }

    fn shape(&mut self) -> Option<f32> {
        self.mpv.get("video-params/aspect")?.parse().ok().filter(|shape: &f32| *shape > 0.0)
    }

    fn set_words(&mut self, look: WordsLook, size: WordsSize) {
        // The colours are Android's #AARRGGBB, which mpv writes the same way.
        let (words, ground, font) = match look {
            WordsLook::Soft => ("#FFFFFFFF", "#00000000", "sans-serif"),
            WordsLook::Cloud => ("#FFFFFFFF", "#73101A2B", "sans-serif"),
            WordsLook::Cream => ("#FFFFEFCF", "#00000000", "serif"),
            WordsLook::Sky => ("#FF141414", "#E6B9D2F5", "sans-serif"),
        };
        let boxed = matches!(look, WordsLook::Cloud | WordsLook::Sky);
        let tall = match size {
            WordsSize::Small => "32",
            WordsSize::Medium => "40",
            WordsSize::Large => "52",
        };
        for (name, value) in [
            ("sub-font", font),
            ("sub-font-size", tall),
            ("sub-bold", "yes"),
            ("sub-color", words),
            ("sub-back-color", if boxed { ground } else { "#80000000" }),
            ("sub-border-style", if boxed { "background-box" } else { "outline-and-shadow" }),
            ("sub-outline-size", if boxed { "0" } else { "1" }),
            ("sub-outline-color", "#66000000"),
            ("sub-shadow-offset", if boxed { "8" } else { "1.5" }),
        ] {
            self.mpv.set(name, value); // an older mpv may not know one of them
        }
    }

    fn add_subtitles(&mut self, file: &Path) {
        self.mpv.command(&["sub-add", &file.to_string_lossy(), "select"]);
    }

    fn set_volume(&mut self, volume: f64) {
        self.mpv.set("volume", &format!("{:.0}", volume.clamp(0.0, 100.0)));
    }

    fn tracks(&mut self) -> Vec<Track> {
        let list = self.mpv.get("track-list").and_then(|list| serde_json::from_str(&list).ok());
        let Some(serde_json::Value::Array(list)) = list else { return Vec::new() };
        let about = |track: &serde_json::Value| {
            let kind = track["type"].as_str()?;
            let id = track["id"].as_i64()?;
            let words = [&track["title"], &track["lang"]].into_iter().filter_map(|word| word.as_str());
            let name = words.collect::<Vec<_>>().join(", ");
            Some(Track {
                id,
                subtitles: match kind {
                    "sub" => true,
                    "audio" => false,
                    _ => return None,
                },
                name: if name.is_empty() { format!("Track {id}") } else { name },
                chosen: track["selected"] == true,
            })
        };
        list.iter().filter_map(about).collect()
    }

    fn choose_track(&mut self, subtitles: bool, id: Option<i64>) {
        let id = id.map_or("no".to_owned(), |id| id.to_string());
        self.mpv.set(if subtitles { "sid" } else { "aid" }, &id);
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        self.close();
    }
}

// ---- The picture ----

type Wake = Box<dyn Fn() + Send + Sync>;

/// Draws the movie into the window. It stays on the window's thread.
pub struct Picture {
    mpv: Arc<Mpv>,
    context: *mut c_void,
    /// mpv holds a pointer to it.
    wake: *mut Wake,
}

unsafe extern "C" fn wake_window(wake: *mut c_void) {
    (*wake.cast::<Wake>())();
}

unsafe extern "C" fn find_gl(find: *mut c_void, name: *const c_char) -> *mut c_void {
    (*find.cast::<&dyn Fn(&CStr) -> *const c_void>())(CStr::from_ptr(name)).cast_mut()
}

impl Picture {
    fn new(mpv: Arc<Mpv>, mut find: &dyn Fn(&CStr) -> *const c_void, wake: Wake) -> Result<Picture, String> {
        // mpv looks everything up right away and doesn't keep `find`.
        let mut init = GlInit { find: find_gl, context: (&raw mut find).cast() };
        let mut params = [
            Param { kind: 1, data: c"opengl".as_ptr().cast_mut().cast() },
            Param { kind: 2, data: (&raw mut init).cast() },
            Param { kind: 0, data: null_mut() },
        ];
        let mut context = null_mut();
        let made = unsafe { (mpv.f.render_context_create)(&mut context, mpv.handle, params.as_mut_ptr()) };
        if made < 0 {
            return Err(format!("mpv can't draw here (error {made})."));
        }
        let wake = Box::into_raw(Box::new(wake));
        unsafe { (mpv.f.render_context_set_update_callback)(context, Some(wake_window), wake.cast()) };
        Ok(Picture { mpv, context, wake })
    }

    /// Draws into an OpenGL framebuffer, whose context has to be current. This leaves OpenGL's settings changed.
    pub fn draw(&self, fbo: u32, width: i32, height: i32) {
        let mut fbo = GlFbo { fbo: fbo as c_int, width, height, format: 0 };
        let (mut flip, mut wait): (c_int, c_int) = (0, 0);
        let mut params = [
            Param { kind: 3, data: (&raw mut fbo).cast() },
            Param { kind: 4, data: (&raw mut flip).cast() },
            Param { kind: 12, data: (&raw mut wait).cast() },
            Param { kind: 0, data: null_mut() },
        ];
        unsafe {
            (self.mpv.f.render_context_update)(self.context); // tells mpv that we have noticed
            (self.mpv.f.render_context_render)(self.context, params.as_mut_ptr());
        }
    }
}

impl Drop for Picture {
    fn drop(&mut self) {
        unsafe {
            (self.mpv.f.render_context_set_update_callback)(self.context, None, null_mut());
            (self.mpv.f.render_context_free)(self.context);
            drop(Box::from_raw(self.wake));
        }
    }
}

// ---- Looking into a file ----

pub struct About {
    pub duration: Option<i64>,
    pub height: Option<i32>,
    pub audio_tracks: i32,
}

/// Opens a movie for a moment, without picture and sound, to find out what it is.
pub fn look_into(path: &Path) -> Option<About> {
    let mpv = Mpv::new(&[("vo", "null"), ("ao", "null"), ("hwdec", "no")]).ok()?;
    mpv.command(&["loadfile", &path.to_string_lossy()]);
    let began = Instant::now();
    while began.elapsed() < Duration::from_secs(10) {
        match mpv.event(0.5) {
            Some((FILE_LOADED, _)) => {
                let list = mpv.get("track-list").and_then(|list| serde_json::from_str::<serde_json::Value>(&list).ok());
                let tracks = list.as_ref().and_then(|list| list.as_array()).cloned().unwrap_or_default();
                let height = tracks.iter().find(|track| track["type"] == "video").and_then(|track| track["demux-h"].as_i64());
                return Some(About {
                    duration: mpv.ms("duration").filter(|ms| *ms > 0),
                    height: height.map(|height| height as i32),
                    audio_tracks: tracks.iter().filter(|track| track["type"] == "audio").count() as i32,
                });
            }
            Some((END_FILE, _)) => return None,
            _ => {}
        }
    }
    None
}

/// Whether there is an engine to play anything with, and what is wrong if not.
pub fn check() -> Result<(), String> {
    functions().map(|_| ())
}
