# KetChi on a computer

One program for macOS, Windows and Linux, written in Rust. It uses the same `rust/core`, `rust/client` and `rust/link` as the
phone, so it speaks the same protocol as KetChi 0.2.3 on phones and TVs. Nothing in those was changed for it.

**So far it has only been tried on one Intel Mac, with a second copy of itself and with the example partner. Nobody has tried it
with a real phone or TV, on Windows, on Linux or on a Mac with an Apple chip.**

## What works

Pairing, choosing a movie, playing in step, streaming in both directions, subtitles, sound tracks, chapters, messages with hearts,
reactions, holding hands, drawing, pinned messages, 3-2-1, movie dates, Watch next, secret notes (written), Hop back in, and
"Still awake?".

## What is still missing compared with the phone

Calls and everything around them (photos, sharing the screen), recording and playing voice messages, sending a movie ahead,
keeping a streamed movie, a smaller copy for slow internet, stepping over damaged parts, a second subtitle language, subtitles
from the internet, connecting one's own TV, a bunny's TV that connects by itself, and updates.

## The player engine

[mpv](https://mpv.io) plays the movies. KetChi looks for it when it starts, in this order: the file in `KETCHI_MPV`, next to KetChi,
and then where the system keeps it.

- **macOS:** inside [IINA](https://iina.io), if that is in Applications, or from Homebrew or MacPorts.
- **Windows:** `libmpv-2.dll` in the same folder as `KetChi.exe`. mpv.io lists who builds it.
- **Linux:** the package `libmpv2` (Debian, Ubuntu) or `mpv-libs` (Fedora).

Usual builds of mpv are under the GPL. KetChi's own code stays under the MIT licence, but whoever hands out both together has to
follow the GPL for the whole package.

## Build it

You need Rust 1.95 or newer.

    cd desktop
    cargo test
    cargo run --release

- **macOS:** `package/mac.sh` makes `dist/KetChi.app` and a zip. `package/licences.py` writes the licence texts after a library changed. It isn't signed by Apple, so it only opens without questions on the Mac that made it.
- **Windows:** install Rust and Microsoft's C++ Build Tools, then `cargo build --release` makes `target\release\KetChi.exe`.
- **Linux:** first `sudo apt install build-essential pkg-config libmpv2 libwayland-dev libxkbcommon-dev libgl1-mesa-dev`, then
  `cargo build --release`.

The scripts in `package/` make what people download, on the system it is for: `mac.sh`, `linux.sh` and `windows.sh`. They stop if the
name of whoever builds it is inside. `.github/workflows/desktop.yml` tests and packs all three on GitHub.

## Try it alone

`KETCHI_FOLDER` puts everything KetChi keeps into another folder, so two of them can run on one computer and pair with each other.
`KETCHI_SILENT=1` turns the sound off completely. In debug builds `KETCHI_DRIVE=1` takes commands from the terminal; they are in
`src/drive.rs`.

## Folders

- `src/watch.rs`: the rules for watching together, as in the phone's MainActivity
- `src/core.rs`: everything behind the window, on a thread of its own
- `src/post.rs`, `chat.rs`, `extras.rs`, `planner.rs`: messages, notes, lists and dates, each like the phone's file
- `src/mpv.rs`, `movie.rs`: the player, and the movie on its way between the two
- `src/screen.rs`, `player.rs`, `talk.rs`, `play.rs`, `sky.rs`, `look.rs`, `art.rs`: what you see. The drawings are the phone's own files
- `tests/movies`: made with mpv's test picture and silence
