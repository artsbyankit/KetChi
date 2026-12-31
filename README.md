<p align="center"><img src="brand/ketchi-app-icon.svg" width="128" alt="KetChi logo"></p>

<h1 align="center">KetChi</h1>

<p align="center">
  Movie night for two bunnies, however far apart you are. 🐰🩵<br>
  Watch the same movie at the same second, and see each other while you do.<br>
  Free, open source, no ads, no accounts.
</p>

<h3 align="center"><a href="https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi.apk">Download for Android</a></h3>

<p align="center"><b><a href="docs/guide.md">How to use it</a></b>, in plain words</p>

<p align="center">
  For phones with Android 11 or newer ·
  <a href="https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi-TV.apk">For Android TV</a> ·
  <a href="https://github.com/artsbyankit/KetChi/releases/latest">Early test for computers</a> ·
  <a href="CHANGELOG.md">What changed</a> ·
  <a href="PRIVACY.md">Privacy</a> ·
  <a href="docs/DEVELOPING.md">Work on KetChi</a>
</p>

<p align="center">
  <img src="docs/pictures/start.png" height="420" alt="The first screen: You're both ready">
  <img src="docs/pictures/pairing.png" height="420" alt="Three pictures to compare before connecting">
</p>
<p align="center"><img src="docs/pictures/movie.png" width="700" alt="A movie with your bunny's video softly beside it, played by a drawn rabbit in this test"></p>
<p align="center"><img src="docs/pictures/hearts.png" width="700" alt="Sky blue hearts floating over the movie, with a pinned message: Wait for me"></p>

**This is an early version.** It has been tested on a Pixel 9a and a Xiaomi TV, mostly with a computer playing
the second bunny. If something goes wrong, please [say so](https://github.com/artsbyankit/KetChi/issues).

## Made for long-distance couples

Whenever you want to spend some time together, don't let the distance get in the way. Pick a movie, and you both see it at the
same second. And if you're both busy, watch a little tonight and hop back in together another day.

## What it does

- **Together to the second.** Play, pause or skip, and it happens on both phones.
- **You see each other, nose to nose.** A video call sits softly beside the movie instead of covering it. Double-tap it to keep a photo
  of you both.
- **Your own files, full quality.** You each play your own copy. If only one of you has the movie, the other can watch it
  from that phone.
- **Chat any time.** Messages, voice messages and hearts, during the movie or without one. Pin "Wait for me" to the screen.
- **Hold hands.** You both rest a finger on the movie. When they meet, a heart beats, and both phones beat with it.
- **Hide a secret note.** Write or speak it for a later scene. It pops up when your bunny gets there.
- **Point at it.** Draw on the movie with a finger, and your bunny sees it. In a call you can also share your screen.
- **Somebody has to go?** **Hop back in** brings you back to where you stopped, even days later. You can also start alone, and your
  bunny lands where you are.
- **On your TV, too.** Connect KetChi on an Android TV with a code. Your phone becomes the remote, and your bunny stays in step.
  If your bunny says yes once, the TV finds them by itself, and your phone can be off.
- **Damaged or incomplete movies.** KetChi steps over the broken part and tells you how much it skipped. Your file isn't changed.
- **Sleepy bunny?** KetChi asks after a while whether you're still watching, and pauses if nobody answers.
- **Plan the next cuddle.** Keep a shared list of movies, and start them with a 3-2-1 on both phones.
- **Use other apps meanwhile.** The movie goes on in a small window, or side by side in split screen.
- **Plan a movie date.** Pick a time, and each of you sees it in your own time zone.
- **Only one of you has the movie?** The other starts watching at once, and the movie is kept on their phone meanwhile. If
  there isn't enough room, it only streams. **Settings > Make room on this phone** shows the biggest videos.
- **Send a movie ahead.** It goes to your bunny's phone overnight, while both phones are on Wi-Fi and on the charger. So movie night
  begins without waiting.
- **Subtitles for both.** Two languages at once if you like. They go to your bunny too, in four looks and three sizes.
  No subtitles? Find them online, 5 a day for free. Subtitles provided by [OpenSubtitles.com](https://www.opensubtitles.com).

## Start

1. Both of you [download KetChi](https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi.apk) and open the
   file. Android asks whether your browser may install apps; allow it. Use Chrome, not the browser inside a chat app.
2. One of you chooses a movie, then taps **Connect with your bunny**, **Show my code** and **Send it with a download link**.
3. The other copies that message, opens KetChi and taps **Connect with your bunny**, then **Type their code**. KetChi
   finds the code by itself.
4. Both phones show three little pictures. If they're the same, tap **Yes, connect us**. You only do this once.
5. Tap **Start watching**.

KetChi plays movies you already have on your phone. It doesn't come with any. It works well with
[BandwidthGoblin](https://github.com/artsbyankit/BandwidthGoblin), a free download manager, which is getting a Firefox
extension soon.

**"App not installed"?** Make sure the phone has at least 1 GB of space left, remove any older test version of KetChi, and
download the file again in Chrome. Phones with 32-bit Android can't run
new versions of KetChi.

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
- Use headphones during a call, or your bunny hears the movie twice.
- If the internet is too slow for the original, the phone with the movie sends a smaller picture. It should be on the charger
  then. A few movies with unusual sound can only be sent as they are.

## Check your download

Each version comes with a checksum, `KetChi.apk.sha256`. With both files in one folder, this says whether the app arrived
unchanged:

    shasum -a 256 -c KetChi.apk.sha256

## Credits

KetChi stands on [VLC](https://www.videolan.org), [WebRTC](https://webrtc.org),
[AndroidX Media3](https://developer.android.com/media/media3) and [iroh](https://iroh.computer). [THIRD_PARTY.md](THIRD_PARTY.md)
lists them with their licences, and [THIRD-PARTY-LICENSES.txt](THIRD-PARTY-LICENSES.txt) has the full texts.

KetChi itself is under the [MIT licence](LICENSE). Made by [artsbyankit](https://github.com/artsbyankit).
