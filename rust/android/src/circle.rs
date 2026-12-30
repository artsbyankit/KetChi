//! The functions in Native.kt for watching with several people. Kotlin holds a circle as a number: a pointer that is valid
//! from `circle` until `leaveCircle`. All calls come from Android's main thread.

use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jlongArray, jstring};
use jni::JNIEnv;

use ketchi_client::{Circle, Presence, Subtitles};
use ketchi_core::SubtitleFormat;

use crate::{movie_file, party, text};

/// # Safety
/// `circle` must come from `circle` and must not have been given to `leaveCircle`.
unsafe fn circle<'a>(circle: jlong) -> &'a mut Circle {
    &mut *(circle as *mut Circle)
}

/// Returns 0, with a Java exception pending, if the ID can't be read.
#[no_mangle]
extern "system" fn Java_app_ketchi_Native_circle(
    mut env: JNIEnv,
    _: JObject,
    client_id: JString,
) -> jlong {
    text(&mut env, &client_id).map_or(0, |id| Box::into_raw(Box::new(Circle::new(&id))) as jlong)
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_seat(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    id: jlong,
    name: JString,
    relay_url: JString,
    code: JString,
) -> jboolean {
    let name = text(&mut env, &name);
    let relay_url = text(&mut env, &relay_url);
    let code = text(&mut env, &code);
    match (name, relay_url, code) {
        (Some(name), Some(relay_url), Some(code)) => {
            circle(handle).seat(id, &name, &relay_url, &code).into()
        }
        _ => 0,
    }
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_unseat(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    id: jlong,
) {
    circle(handle).unseat(id);
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_openedInCircle(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    duration: jlong,
    position: jlong,
) {
    circle(handle).opened(duration, position);
}

/// Returns [playing, position], with -1 for "leave it as it is", and then an ID and a presence for every guest.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_tickCircle(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    playing: jboolean,
    position: jlong,
    buffering: jboolean,
) -> jlongArray {
    let circle = circle(handle);
    let order = circle.tick(playing != 0, position, buffering != 0);
    let mut values = vec![
        order.map_or(-1, |order| i64::from(order.playing)),
        order.map_or(-1, |order| order.position),
    ];
    for (id, presence) in circle.guests() {
        values.push(id);
        values.push(match presence {
            Presence::Away => 0,
            Presence::Opening => 1,
            Presence::Here => 2,
        });
    }
    let array = env.new_long_array(values.len() as i32).and_then(|array| {
        env.set_long_array_region(&array, 0, &values)
            .map(|()| array)
    });
    array.map_or(std::ptr::null_mut(), |array| array.into_raw())
}

/// Takes over `file`, a file descriptor open for reading.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_offerToCircle(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    file: jint,
    size: jlong,
) {
    circle(handle).offer(size.max(0) as u64, movie_file(file));
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_shareSubtitlesInCircle(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    extension: JString,
    content: JByteArray,
) {
    let format =
        text(&mut env, &extension).and_then(|extension| SubtitleFormat::from_extension(&extension));
    if let (Some(format), Ok(content)) = (format, env.convert_byte_array(&content)) {
        circle(handle).share_subtitles(Subtitles { format, content });
    }
}

/// To every guest who is here, or only to the one with this `id` if it isn't -1.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_sendToCircle(
    mut env: JNIEnv,
    _: JObject,
    handle: jlong,
    id: jlong,
    signal: JString,
) {
    if let Some(signal) = text(&mut env, &signal) {
        if id < 0 {
            circle(handle).send_signal(&signal);
        } else {
            circle(handle).answer(id, &signal);
        }
    }
}

/// A JSON list of [id, signal], or null if there is nothing new.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_takeFromCircle(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    let signals = circle(handle).take_signals();
    if signals.is_empty() {
        return std::ptr::null_mut();
    }
    serde_json::to_string(&signals)
        .ok()
        .and_then(|signals| env.new_string(signals).ok())
        .map_or(std::ptr::null_mut(), |signals| signals.into_raw())
}

#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_leaveCircle(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    Box::from_raw(handle as *mut Circle).leave();
}

/// Among several people nobody waits for this phone.
#[no_mangle]
unsafe extern "system" fn Java_app_ketchi_Native_followLoosely(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    on: jboolean,
) {
    party(handle).follow_loosely(on != 0);
}
