/// Milliseconds on a clock that never jumps and, on Android, keeps counting while the phone sleeps.
#[cfg(target_os = "android")]
pub fn now() -> i64 {
    let mut time = libc::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    // SAFETY: `time` is a valid place to write one timespec.
    unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut time) };
    time.tv_sec as i64 * 1_000 + time.tv_nsec as i64 / 1_000_000
}

#[cfg(not(target_os = "android"))]
pub fn now() -> i64 {
    use std::sync::OnceLock;
    use std::time::Instant;
    static START: OnceLock<Instant> = OnceLock::new();
    START.get_or_init(Instant::now).elapsed().as_millis() as i64
}
