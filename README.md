<p align="center"><img src="brand/ketchi-app-icon.svg" width="128" alt="KetChi logo"></p>

<h1 align="center">KetChi</h1>

<p align="center">
  Movie night for two, however far apart you are.<br>
  Watch the same movie at the same second, and see each other while you do.<br>
  Free, open source, no ads, no accounts.
</p>

<h3 align="center"><a href="https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi.apk">Download for Android</a></h3>

<p align="center">
  For phones with Android 11 or newer ·
  <a href="CHANGELOG.md">What changed</a> ·
  <a href="PRIVACY.md">Privacy</a> ·
  <a href="docs/DEVELOPING.md">Work on KetChi</a>
</p>

<p align="center">
  <img src="docs/pictures/start.png" height="420" alt="The first screen: You're both ready">
  <img src="docs/pictures/pairing.png" height="420" alt="Three pictures to compare before connecting">
</p>
<p align="center"><img src="docs/pictures/movie.png" width="700" alt="A movie with the partner's video softly beside it, played by a drawn rabbit in this test"></p>
<p align="center"><img src="docs/pictures/hearts.png" width="700" alt="Sky blue hearts floating over the movie, with a pinned message: Wait for me"></p>

**This is an early version.** It has been tested on one phone, a Pixel 9a, with a computer playing the partner. It hasn't
been tried between two phones yet. If something goes wrong, please [say so](https://github.com/artsbyankit/KetChi/issues).

## What it does

- **Together to the second.** Play, pause or skip, and it happens on both phones.
- **You see each other.** A video call sits softly beside the movie instead of covering it. Double-tap it to keep a photo
  of you both.
- **Your own files, full quality.** You each play your own copy. If only one of you has the movie, the other can watch it
  from that phone.
- **Say something without talking.** Send short messages, hearts and other reactions, or pin "Wait for me" to the screen.
- **Plan a movie date.** Pick a time, and each of you sees it in your own time zone.
- **Subtitles for both.** They go to your partner too, in four looks and three sizes.

## Start

1. Both of you [download KetChi](https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi.apk) and open the
   file. Android asks whether your browser may install apps; allow it. Use Chrome, not the browser inside a chat app.
2. One of you chooses a movie, then taps **Send invitation** and **Show my code**.
3. The other opens **Settings > Your partner**, taps **Type their code** and types it.
4. Both phones show three little pictures. If they're the same, tap **Yes, connect us**. You only do this once.
5. Tap **Start watching**.

KetChi plays movies you already have on your phone. It doesn't come with any. It works well with
[BandwidthGoblin](https://github.com/artsbyankit/BandwidthGoblin), a free download manager, which is getting a Firefox
extension soon.

**"App not installed"?** Make sure the phone has at least 1 GB of space left, remove any older test version of KetChi, and
download the file again in Chrome. If it still says so, the phone may need
[the version for 32-bit phones](https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi-32bit.apk).

**To update,** download the new version and open it. Don't uninstall the old one first: that deletes your messages and the
connection between your phones.

## Private by design

Movies, messages and calls go from phone to phone, encrypted. There's no account and no KetChi server, and nothing you
send is kept in a cloud. Free public servers help the phones find each other, and see their internet addresses when they do.
[The privacy page](PRIVACY.md) has the details.

## Good to know

- Both of you need KetChi open for messages and dates to arrive.
- Some networks don't allow a direct connection. KetChi then uses a slower helper, still encrypted. It's too slow for
  streaming, so download the movie on both phones. Video calls may not connect on such networks.
- Use headphones during a call, or your partner hears the movie twice.
- There's no smaller version of a streamed movie yet, so big files need a fast connection.

## Check your download

Each version comes with a checksum, `KetChi.apk.sha256`. With both files in one folder, this says whether the app arrived
unchanged:

    shasum -a 256 -c KetChi.apk.sha256

## Credits

KetChi stands on [VLC](https://www.videolan.org), [WebRTC](https://webrtc.org),
[AndroidX Media3](https://developer.android.com/media/media3) and [iroh](https://iroh.computer). [THIRD_PARTY.md](THIRD_PARTY.md)
lists them with their licences, and [THIRD-PARTY-LICENSES.txt](THIRD-PARTY-LICENSES.txt) has the full texts.

KetChi itself is under the [MIT licence](LICENSE). Made by [artsbyankit](https://github.com/artsbyankit).
