//! The functions declared in Native.kt. Kotlin holds a party as a number: a pointer that is valid
//! from `join` until `leave`. All calls come from Android's main thread.

mod circle;

use std::fs::File;
use std::mem::ManuallyDrop;
use std::os::fd::FromRawFd;
use std::os::unix::fs::FileExt;
use std::sync::Arc;
use std::time::Duration;

use jni::objects::{JByteArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jintArray, jlong, jlongArray, jstring};
use jni::JNIEnv;

use ketchi_client::{
    fingerprint, receive_mail, send_mail, update_plan, MailError, MovieReader, Party, PlanError,
    ReadMovie, Status, Subtitles,
};
use ketchi_core::{
    chapters, gaps, pick_subtitles, PlanUpdate, QualityChooser, SubtitleFormat, Talk, QUALITIES,
};
use ketchi_link::Link;

fn text(env: &mut JNIEnv, value: &JString) -> Option<String> {
    env.get_string(value).ok().map(Into::into)
}

/// # Safety
/// `party` must come from `join` and must not have been given to `leave`.
unsafe fn party<'a>(party: jlong) -> &'a Party {
    &*(party as *const Party)
}

/// Returns 0, with a Java exception pending, if a string can't be read.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_join(
    mut env: JNIEnv,
    _: JObject,
    relay_url: JString,
    code: JString,
    client_id: JString,
) -> jlong {
    let relay_url = text(&mut env, &relay_url);
    let code = text(&mut env, &code);
    let client_id = text(&mut env, &client_id);
    match (relay_url, code, client_id) {
        (Some(relay_url), Some(code), Some(client_id)) => {
            Box::into_raw(Box::new(Party::join(&relay_url, &code, &client_id))) as jlong
        }
        _ => 0,
    }
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_opened(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    duration: jlong,
    position: jlong,
) {
    party(handle).opened(duration, position);
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_viewerActed(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    playing: jboolean,
    position: jlong,
) {
    party(handle).viewer_acted(playing != 0, position);
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_hold(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    playing: jboolean,
) {
    party(handle).hold(playing != 0);
}

/// Returns [playing, seek, speed in percent, status], with -1 for "leave as it is".
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_tick(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    position: jlong,
    buffering: jboolean,
) -> jlongArray {
    let tick = party(handle).tick(position, buffering != 0);
    let status = match tick.status {
        Status::Connecting => 0,
        Status::WaitingForPartner => 1,
        Status::PartnerOpening => 2,
        Status::DifferentLengths => 3,
        Status::Together => 4,
        Status::RoomFull => 5,
    };
    let values = [
        tick.playing.map_or(-1, i64::from),
        tick.seek.unwrap_or(-1),
        (tick.speed * 100.0).round() as i64,
        status,
    ];
    let array = env.new_long_array(values.len() as i32).and_then(|array| {
        env.set_long_array_region(&array, 0, &values)
            .map(|()| array)
    });
    // On failure Java already has an exception waiting, so what we return is ignored.
    array.map_or(std::ptr::null_mut(), |array| array.into_raw())
}

/// `extension` must be one the app has already checked; anything else is ignored.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_shareSubtitles(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    extension: JString,
    content: JByteArray,
) {
    let format =
        text(&mut env, &extension).and_then(|extension| SubtitleFormat::from_extension(&extension));
    if let (Some(format), Ok(content)) = (format, env.convert_byte_array(&content)) {
        party(handle).share_subtitles(Subtitles { format, content });
    }
}

/// Saves newly arrived subtitles in `folder` and returns the file's path, or null if there are none.
/// Nothing the partner sends is used in the file's name except its format.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_takeSubtitles(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    folder: JString,
) -> jstring {
    let Some(subtitles) = party(handle).take_subtitles() else {
        return std::ptr::null_mut();
    };
    let Some(folder) = text(&mut env, &folder) else {
        return std::ptr::null_mut();
    };
    let path = format!("{folder}/partner.{}", subtitles.format.extension());
    if std::fs::write(&path, subtitles.content).is_err() {
        return std::ptr::null_mut(); // the movie simply goes on without them
    }
    env.new_string(path)
        .map_or(std::ptr::null_mut(), |path| path.into_raw())
}

/// Returns the position in `files` of the subtitles that belong to `movie`, or -1.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_pickSubtitles(
    mut env: JNIEnv,
    _: JObject,
    movie: JString,
    files: JObjectArray,
) -> jint {
    let Some(movie) = text(&mut env, &movie) else {
        return -1;
    };
    let mut names = Vec::new();
    for index in 0..env.get_array_length(&files).unwrap_or(0) {
        let Ok(name) = env.get_object_array_element(&files, index) else {
            return -1;
        };
        let name = JString::from(name);
        names.push(text(&mut env, &name).unwrap_or_default());
        // A big folder would otherwise run out of room for references.
        let _ = env.delete_local_ref(name);
    }
    pick_subtitles(&movie, &names).map_or(-1, |index| index as jint)
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_leave(_: JNIEnv, _: JObject, handle: jlong) {
    Box::from_raw(handle as *mut Party).leave();
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_askForMovie(_: JNIEnv, _: JObject, handle: jlong) {
    party(handle).ask_for_movie();
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_partnerAsks(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jboolean {
    party(handle).partner_asks().into()
}

/// Takes over `file`, a file descriptor open for reading.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_offerMovie(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    file: jint,
    size: jlong,
) {
    party(handle).offer_movie(size.max(0) as u64, movie_file(file));
}

/// # Safety
/// `file` must be an open file descriptor that nobody else closes.
unsafe fn movie_file(file: jint) -> ReadMovie {
    let file = File::from_raw_fd(file);
    Arc::new(move |from: u64, length: usize| {
        let mut content = vec![0; length];
        let mut filled = 0;
        while filled < length {
            match file.read_at(&mut content[filled..], from + filled as u64)? {
                0 => break,
                count => filled += count,
            }
        }
        content.truncate(filled);
        Ok(content)
    })
}

/// Where each part of a smaller copy begins in what the partner reads. A part is never this long.
const PART_SLOT: u64 = 64 * 1024 * 1024;
/// A part may still be in the making. The partner's phone asks again after twenty seconds.
const PART_WAIT: std::time::Duration = std::time::Duration::from_secs(18);

/// Reads `length` bytes of a smaller copy, whose parts LighterCopy.kt puts into `folder` when they are ready. Every part begins
/// with its length. Behind its end there is nothing.
fn read_part(folder: &std::path::Path, from: u64, length: usize) -> std::io::Result<Vec<u8>> {
    let (part, at) = (from / PART_SLOT, from % PART_SLOT);
    let file = folder.join(format!("{part}.mp4"));
    let began = std::time::Instant::now();
    if !file.exists() {
        std::fs::write(folder.join("want"), part.to_string())?;
    }
    let file = loop {
        match File::open(&file) {
            Ok(file) => break file,
            Err(_) if began.elapsed() < PART_WAIT && folder.exists() => {
                std::thread::sleep(std::time::Duration::from_millis(50));
            }
            Err(error) => return Err(error),
        }
    };
    let size = file.metadata()?.len();
    let mut content = Vec::with_capacity(length);
    let mut at = at;
    if at < 8 {
        content.extend(&size.to_le_bytes()[at as usize..]);
        at = 8;
    }
    let left = (size + 8).saturating_sub(at).min((length - content.len()) as u64) as usize;
    let begin = content.len();
    content.resize(begin + left, 0);
    file.read_exact_at(&mut content[begin..], at - 8)?;
    if at == 8 {
        // Whoever reads the beginning goes on to the next part soon, so it should be made in time.
        std::fs::write(folder.join("want"), part.to_string())?;
    }
    Ok(content)
}

/// Offers a smaller copy of the movie instead, in `parts` parts.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_offerLighter(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    folder: JString,
    parts: jint,
) {
    let Some(folder) = text(&mut env, &folder).map(std::path::PathBuf::from) else {
        return;
    };
    let size = parts.max(0) as u64 * PART_SLOT;
    party(handle).offer_movie(
        size,
        Arc::new(move |from, length| read_part(&folder, from, length)),
    );
}

/// The partner in one room gets the movie that we may stream in another.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_passMovie(
    _: JNIEnv,
    _: JObject,
    from: jlong,
    to: jlong,
    size: jlong,
) {
    party(from).pass_movie(party(to), size.max(0) as u64);
}

/// Returns 0 if the partner hasn't offered to stream.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_offeredSize(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jlong {
    party(handle).offered_size().map_or(0, |size| size as jlong)
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_say(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    words: JString,
) {
    if let Some(words) = text(&mut env, &words) {
        party(handle).say(&words);
    }
}

/// Keeps `words` on both screens. Empty words take the message down.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_pin(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    words: JString,
) {
    if let Some(words) = text(&mut env, &words) {
        party(handle).pin(&words);
    }
}

/// Returns null if there is none, or the words after "+" if they are ours and "-" if not.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_pinned(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    party(handle)
        .pinned()
        .map(|pinned| format!("{}{}", if pinned.mine { '+' } else { '-' }, pinned.text))
        .and_then(|text| env.new_string(text).ok())
        .map_or(std::ptr::null_mut(), |text| text.into_raw())
}

/// Returns null if the partner has said nothing new.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_takeMessage(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    party(handle)
        .take_message()
        .and_then(|text| env.new_string(text).ok())
        .map_or(std::ptr::null_mut(), |text| text.into_raw())
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_sendSignal(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    signal: JString,
) {
    if let Some(signal) = text(&mut env, &signal) {
        party(handle).send_signal(signal);
    }
}

/// Returns everything new as a JSON list of texts, or null if there is nothing.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_takeSignals(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    let signals = party(handle).take_signals();
    if signals.is_empty() {
        return std::ptr::null_mut();
    }
    json(&env, &signals)
}

/// Returns a JSON list of `IceServer`s.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_iceServers(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    json(&env, &party(handle).ice_servers())
}

fn json(env: &JNIEnv, value: &impl serde::Serialize) -> jstring {
    serde_json::to_string(value)
        .ok()
        .and_then(|text| env.new_string(text).ok())
        .map_or(std::ptr::null_mut(), |text| text.into_raw())
}

/// Give it to `closeChooser` in the end.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_qualityChooser(_: JNIEnv, _: JObject) -> jlong {
    Box::into_raw(Box::new(QualityChooser::default())) as jlong
}

/// Returns [height, frames per second, most to send in kbit/s].
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_chooseQuality(
    env: JNIEnv,
    _: JObject,
    chooser: jlong,
    available: jint,
    strained: jboolean,
) -> jintArray {
    let chooser = &mut *(chooser as *mut QualityChooser);
    let quality = QUALITIES[chooser.check(available, strained != 0)];
    let values = [quality.height, quality.fps, quality.most];
    let array = env
        .new_int_array(3)
        .and_then(|array| env.set_int_array_region(&array, 0, &values).map(|()| array));
    array.map_or(std::ptr::null_mut(), |array| array.into_raw())
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_closeChooser(
    _: JNIEnv,
    _: JObject,
    chooser: jlong,
) {
    drop(Box::from_raw(chooser as *mut QualityChooser));
}

/// Give it to `closeTalk` in the end.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_talk(_: JNIEnv, _: JObject) -> jlong {
    Box::into_raw(Box::new(Talk::default())) as jlong
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_hear(
    _: JNIEnv,
    _: JObject,
    talk: jlong,
    ours: f64,
    theirs: f64,
) -> jboolean {
    (*(talk as *mut Talk)).hear(ours, theirs).into()
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_closeTalk(_: JNIEnv, _: JObject, talk: jlong) {
    drop(Box::from_raw(talk as *mut Talk));
}

/// The reader outlives the party if need be. Give it to `closeReader` in the end.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_movieReader(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jlong {
    Box::into_raw(Box::new(party(handle).movie_reader())) as jlong
}

/// Called on the player's loading thread. PartnerMovie.kt makes sure the reader isn't closed
/// meanwhile. Returns null if nothing has arrived yet.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_readMovie(
    env: JNIEnv,
    _: JObject,
    reader: jlong,
    at: jlong,
    wait_ms: jlong,
) -> jbyteArray {
    let reader = &*(reader as *const MovieReader);
    let wait = Duration::from_millis(wait_ms.max(0) as u64);
    reader
        .read(at.max(0) as u64, wait)
        .and_then(|part| env.byte_array_from_slice(&part).ok())
        .map_or(std::ptr::null_mut(), |part| part.into_raw())
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_closeReader(_: JNIEnv, _: JObject, reader: jlong) {
    drop(Box::from_raw(reader as *mut MovieReader));
}

/// `file` stays open and belongs to the caller. Returns null if it can't be read.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_fingerprint(
    env: JNIEnv,
    _: JObject,
    file: jint,
) -> jstring {
    let file = ManuallyDrop::new(File::from_raw_fd(file));
    fingerprint(&*file)
        .ok()
        .and_then(|fingerprint| env.new_string(fingerprint).ok())
        .map_or(std::ptr::null_mut(), |text| text.into_raw())
}

/// The movie's chapters as JSON. `file` stays open and belongs to the caller.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_chapters(
    env: JNIEnv,
    _: JObject,
    file: jint,
) -> jstring {
    let file = ManuallyDrop::new(File::from_raw_fd(file));
    chapters(&*file)
        .ok()
        .and_then(|found| serde_json::to_string(&found).ok())
        .and_then(|found| env.new_string(found).ok())
        .map_or(std::ptr::null_mut(), |text| text.into_raw())
}

/// The damaged places of an MKV or WebM file as JSON. This can take a while. `file` stays open and belongs to the caller.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_gaps(
    env: JNIEnv,
    _: JObject,
    file: jint,
) -> jstring {
    let file = ManuallyDrop::new(File::from_raw_fd(file));
    gaps(&*file, |file, at| next_data(file, at))
        .ok()
        .and_then(|found| serde_json::to_string(&found).ok())
        .and_then(|found| env.new_string(found).ok())
        .map_or(std::ptr::null_mut(), |text| text.into_raw())
}

/// Files that were never filled have gigabytes of nothing in them, which Android can skip at once.
#[cfg(target_os = "android")]
fn next_data(file: &File, at: u64) -> u64 {
    let found = unsafe {
        libc::lseek64(
            std::os::fd::AsRawFd::as_raw_fd(file),
            at as i64,
            libc::SEEK_DATA,
        )
    };
    u64::try_from(found).unwrap_or(at)
}

/// Only for the tests, which run on a computer.
#[cfg(not(target_os = "android"))]
fn next_data(_: &File, at: u64) -> u64 {
    at
}

/// Waits for the network. Takes a `PlanUpdate` and returns a `Plan` with `match` added, both as
/// JSON, or "full", or null when offline.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_updatePlan(
    mut env: JNIEnv,
    _: JObject,
    relay_url: JString,
    code: JString,
    client_id: JString,
    update: JString,
) -> jstring {
    let mut answer = || {
        let relay_url = text(&mut env, &relay_url)?;
        let code = text(&mut env, &code)?;
        let client_id = text(&mut env, &client_id)?;
        let update: PlanUpdate = serde_json::from_str(&text(&mut env, &update)?).ok()?;
        let plan = match update_plan(&relay_url, &code, &client_id, &update) {
            Ok(plan) => plan,
            Err(PlanError::Full) => return Some("full".to_owned()),
            Err(PlanError::Offline) => return None,
        };
        let theirs = plan.partner.as_ref().and_then(|p| p.movie.as_ref());
        let matching = update.me.movie.as_ref().zip(theirs);
        let mut json = serde_json::to_value(&plan).ok()?;
        json["match"] = serde_json::to_value(matching.map(|(a, b)| a.compare(b))).ok()?;
        Some(json.to_string())
    };
    answer()
        .and_then(|answer| env.new_string(answer).ok())
        .map_or(std::ptr::null_mut(), |answer| answer.into_raw())
}

/// 0: sent, 1: offline, 2: the partner's KetChi is too old for letters.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_sendMail(
    mut env: JNIEnv,
    _: JObject,
    relay_url: JString,
    code: JString,
    client_id: JString,
    letter: JString,
) -> jint {
    let all = [&relay_url, &code, &client_id, &letter].map(|part| text(&mut env, part));
    let [Some(relay_url), Some(code), Some(client_id), Some(letter)] = all else {
        return 1;
    };
    match send_mail(&relay_url, &code, &client_id, &letter) {
        Ok(()) => 0,
        Err(MailError::Offline) => 1,
        Err(MailError::Unknown) => 2,
    }
}

/// A JSON list of letters, "old" if the partner's KetChi is too old for them, or null when offline.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_receiveMail(
    mut env: JNIEnv,
    _: JObject,
    relay_url: JString,
    code: JString,
    client_id: JString,
    after: jlong,
) -> jstring {
    let all = [&relay_url, &code, &client_id].map(|part| text(&mut env, part));
    let [Some(relay_url), Some(code), Some(client_id)] = all else {
        return std::ptr::null_mut();
    };
    let answer = match receive_mail(&relay_url, &code, &client_id, after) {
        Ok(letters) => serde_json::to_string(&letters).ok(),
        Err(MailError::Unknown) => Some("old".to_owned()),
        Err(MailError::Offline) => None,
    };
    answer
        .and_then(|answer| env.new_string(answer).ok())
        .map_or(std::ptr::null_mut(), |answer| answer.into_raw())
}

/// # Safety
/// `link` must come from `startLink`, which lasts as long as the app.
unsafe fn link<'a>(link: jlong) -> &'a Link {
    &*(link as *const Link)
}

/// Returns 0 if the phone's storage doesn't work. Call it once for every folder: `context` is kept for good.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_startLink(
    mut env: JNIEnv,
    _: JObject,
    context: JObject,
    folder: JString,
) -> jlong {
    let (Ok(vm), Ok(context), Some(folder)) = (
        env.get_java_vm(),
        env.new_global_ref(context),
        text(&mut env, &folder),
    ) else {
        return 0;
    };
    // Looking up addresses needs to ask Android for its settings.
    // There may be a second link, to a TV.
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        ndk_context::initialize_android_context(
            vm.get_java_vm_pointer().cast(),
            context.as_raw().cast(),
        );
        std::mem::forget(context);
    });
    Link::start(folder.as_ref()).map_or(0, |link| Box::into_raw(Box::new(link)) as jlong)
}

/// The state as JSON, with the address and the room once there is a partner.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_linkState(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    let link = link(handle);
    serde_json::to_value(link.state())
        .ok()
        .and_then(|mut state| {
            state["address"] = link.address().into();
            state["room"] = link.room().into();
            state["home"] = link.is_at_home().into();
            env.new_string(state.to_string()).ok()
        })
        .map_or(std::ptr::null_mut(), |state| state.into_raw())
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_linkId(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    env.new_string(link(handle).id())
        .map_or(std::ptr::null_mut(), |id| id.into_raw())
}

/// Connects with a device that the partner has introduced. Ask the viewer before.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_linkTrust(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    id: JString,
    room: JString,
    hosts: jboolean,
) -> jboolean {
    let (Some(id), Some(room)) = (text(&mut env, &id), text(&mut env, &room)) else {
        return 0;
    };
    link(handle).trust(&id, &room, hosts != 0).into()
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_linkDo(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    what: jint,
    code: JString,
) {
    let link = link(handle);
    match what {
        0 => link.invite(),
        1 => {
            if let Some(code) = text(&mut env, &code) {
                link.join(&code);
            }
        }
        2 => link.answer(true),
        3 => link.answer(false),
        4 => link.cancel(),
        5 => link.forget_partner(),
        7 => link.new_code(),
        _ => link.network_changed(),
    }
}
