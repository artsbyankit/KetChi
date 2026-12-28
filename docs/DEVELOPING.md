# Working on KetChi

## Build the app

You need JDK 17, Android SDK 36, NDK 27.3.13750724, Rust and `cargo-ndk`, plus the Android targets:

    rustup target add aarch64-linux-android armv7-linux-androideabi

Open this folder in Android Studio and press Run, or run `./gradlew assembleDebug` with `JAVA_HOME` and
`ANDROID_HOME` set. Gradle builds the Rust library first. This makes "KetChi test", a separate app next to the real one.

## Make a new version

    ./release.sh 0.2.0

This runs the tests, raises the version number, signs the app and puts `KetChi-0.2.0.apk` and its checksum,
`KetChi-0.2.0.apk.sha256`, in the folder above this one. `../KetChi-github` gets the files to
attach to a GitHub release: `KetChi.apk` for phones and `KetChi-TV.apk` for TVs. Finding subtitles online needs a free key from
OpenSubtitles.com in `../KetChi-key/opensubtitles.txt`; without it, KetChi leaves that button out. Send the APK and open it on the phone: it installs over the old
version and keeps the pairing and messages.

- **The key:** phones only accept an update signed with the same key. It is in `../KetChi-key`, or wherever `KETCHI_KEY`
  points. Keep a copy somewhere safe and never publish it. Without it, KetChi has to be uninstalled first, which deletes
  the pairing and messages.
- **The checksum:** `shasum -a 256 -c KetChi-0.2.0.apk.sha256` says whether the file arrived whole and unchanged.
- **Who signed it:** `apksigner verify --print-certs KetChi-0.2.0.apk` has to show
  `843bf2c6c3ec15116630c2436f3be98b39c7fc84686f83f6c2e4e90f612ba68e`.

## Test the Rust code

    cd rust
    cargo test

To try the app with only one phone, run a pretend partner. The last number is the movie's length in
milliseconds. Then type `play`, `pause` or `seek 60000`:

    cargo run -p ketchi-client --example partner -- http://localhost:8787 PARTYCODE 120000

## Folders

- `rust/core`: messages, and how drift is measured and corrected
- `rust/relay`: passes play, pause and seek between phones; runs inside the app, or on a server
- `rust/link`: pairing, and the encrypted connection from phone to phone
- `rust/client`: connection, clock matching, syncing and subtitle sharing, for any platform
- `rust/android`: the thin bridge between the client and the Android app
- `app`: the Android screens and video player, in Kotlin

Another platform needs only its own screens and video player on top of `rust/client`. It calls `tick` about
ten times a second and does what the answer says; `rust/client/examples/partner.rs` is a complete example.

The player is Android's Media3 rather than Rust, because it uses the phone's video hardware and handles
subtitles.

## Phone to phone

After pairing, the two phones talk to each other directly, using [iroh](https://iroh.computer). The phone that showed the
code runs the relay from `rust/relay` inside the app, and the other one reaches it through the encrypted connection.

- **Pairing:** the code only leads the phones to each other. The three pictures come from both phones' keys, so someone
  in between would show different ones. The phone that showed the code has to accept.
- **What is kept:** the pairing, planned dates and messages, in KetChi's own folder on both phones. Updates keep them.
  Uninstalling KetChi or clearing its data removes them. They are left out of Android's cloud backup.
- **What others see:** iroh's free public servers help the phones find each other, so they see both internet addresses.
  If the networks don't allow a direct way, they also pass the data on. It stays encrypted, but is too slow to stream a movie.
- **Both phones need KetChi open** for new dates and messages to arrive.

`rust/link/examples/phone.rs` plays the second phone on a computer. The tests that need the internet run with
`cargo test -p ketchi-link -- --ignored`.

## Run the relay

This is optional: only for people who want a server of their own instead of pairing. That way isn't encrypted from phone
to phone, so whoever runs the server can read what passes through it.

    cd rust
    cargo run --release -p ketchi-relay

It listens on port 8787, or on `PORT` if set. It must run as one process, because rooms are kept
in memory. Set `PLANS_FILE` to a file name to keep planned dates when it restarts.

### In different cities or countries

Both phones must be able to reach the relay over the internet, at an `https://` address.

- **For one evening:** run the relay on a computer, then install Cloudflare's `cloudflared` and run
  `cloudflared tunnel --url http://localhost:8787`. It prints a temporary `https://` address to enter
  on both phones. The computer must stay on, and the address changes each time.
- **Always on:** deploy the `rust` folder to any host that runs Docker and gives you `https://`. A
  `Dockerfile` is included. Hosts that put idle apps to sleep may be slow to connect at first.

### On the same Wi-Fi, for testing

Use a debug build of the app and `http://<computer's IP address>:8787`.

Anyone with the party code can take a free place in the room.

**What the relay sees:** the code, your time zones, the planned date, your movies' names, lengths and
fingerprints, your short messages, and shared subtitles. A streamed movie passes through it piece by piece and is
not kept. Video calls don't pass through it. To set up a call, each phone also asks `stun.cloudflare.com` for its own
internet address.

### Calls on difficult networks

Some networks don't allow direct connections. For those the relay's owner can set `TURN_URL`, `TURN_USERNAME` and
`TURN_PASSWORD` to a TURN server of their own. Without one, calls on such networks don't connect.

## Opening a movie from another app

KetChi accepts `ACTION_VIEW` with a `content://` video, for example from BandwidthGoblin. Give read permission with
`FLAG_GRANT_READ_URI_PERMISSION`. Subtitle files can come along as further `ClipData` items; subtitles inside the
movie file are found by themselves.

## Trying something quickly

`./gradlew :app:assembleTrial -Pquick` builds the Rust part only for 64-bit phones and with fewer optimisations. If only Kotlin changed,
`-x buildRust` leaves the Rust part out. Releases always go through `release.sh`, which builds everything properly.

## After changing a library

Run `python3 docs/licences.py`. It writes `THIRD-PARTY-LICENSES.txt` again.

The bugs found so far are in [BUGS.md](BUGS.md).
