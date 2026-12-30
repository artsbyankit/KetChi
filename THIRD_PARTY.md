# Other people's work in KetChi

KetChi itself is under the MIT licence. The app also contains:

| What | Used for | Licence |
|---|---|---|
| [libVLC for Android](https://code.videolan.org/videolan/libvlc-android) 3.7.8 | Playing files Android can't | LGPL 2.1 or later |
| [WebRTC](https://webrtc.org), built by [webrtc-sdk](https://github.com/webrtc-sdk/android) 150.7871.10 | Video calls | BSD 3-Clause |
| [AndroidX and Media3](https://developer.android.com/jetpack/androidx) | The player and app basics | Apache 2.0 |
| [Kotlin and its coroutines](https://kotlinlang.org) | The Android app | Apache 2.0 |
| [iroh](https://github.com/n0-computer/iroh) 1.7 | The encrypted connection from phone to phone | MIT or Apache 2.0 |
| Rust libraries listed in `rust/Cargo.lock`, among them tokio, axum, reqwest, rustls and serde | Relay and syncing | Mostly MIT or Apache 2.0; each names its own |
| [wasm-bindgen](https://github.com/wasm-bindgen/wasm-bindgen) 0.2.131 | KetChi in a browser. All its libraries are in `web/public/licences.txt` | MIT or Apache 2.0 |

libVLC is used unchanged, as a separate library (`libvlc.so`) inside the app. You may replace it with
your own version: change the version in `app/build.gradle.kts` and build the app again.
