//! Keeps the screen on while a movie plays.

#[derive(Default)]
pub struct Awake {
    #[cfg(unix)]
    helper: Option<std::process::Child>,
    #[cfg(windows)]
    on: bool,
}

impl Awake {
    /// Both systems bring a small program for this. Without it, the screen may go dark, and nothing else happens.
    #[cfg(unix)]
    pub fn keep(&mut self, on: bool) {
        use std::process::{Command, Stdio};
        if on && self.helper.is_none() {
            let mut command = if cfg!(target_os = "macos") {
                let mut command = Command::new("/usr/bin/caffeinate");
                command.args(["-d", "-i", "-w", &std::process::id().to_string()]); // it ends with KetChi
                command
            } else {
                let mut command = Command::new("systemd-inhibit");
                let ends = format!("while kill -0 {}; do sleep 5; done", std::process::id());
                command.args(["--what=idle", "--who=KetChi", "--why=Movie", "sh", "-c", &ends]);
                command
            };
            command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
            self.helper = command.spawn().ok();
        } else if !on {
            if let Some(mut helper) = self.helper.take() {
                let _ = helper.kill();
                let _ = helper.wait();
            }
        }
    }

    /// Call it from the same thread every time.
    #[cfg(windows)]
    pub fn keep(&mut self, on: bool) {
        #[link(name = "kernel32")]
        extern "system" {
            fn SetThreadExecutionState(flags: u32) -> u32;
        }
        const CONTINUOUS: u32 = 0x8000_0000;
        const SYSTEM: u32 = 1;
        const DISPLAY: u32 = 2;
        if self.on != on {
            self.on = on;
            // SAFETY: it takes a number and returns one.
            unsafe { SetThreadExecutionState(if on { CONTINUOUS | SYSTEM | DISPLAY } else { CONTINUOUS }) };
        }
    }
}

impl Drop for Awake {
    fn drop(&mut self) {
        self.keep(false);
    }
}
