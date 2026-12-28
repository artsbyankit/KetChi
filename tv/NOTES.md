# KetChi for Android TV

State of 28 December 2026, 09:20. Nothing is published.

## In short

- **Works on a real TV** (tried until 08:46): finding and playing movies, pausing, jumping, "Carry on", dark and light, normal and
  performance, all with only the remote.
- **Real connection since then** (`Live.kt`): to the owner's phone as a second screen, or to a partner directly. The main session has
  tried pairing, "waiting for you" and movie details between the TV and a Pixel. The fixes and features below are newer than that.
- **Built, but not tried on any device:** everything under "New and untested".
- **One TV so far:** a Xiaomi with Android 14, 2 GB of memory and 32-bit apps.

## New and untested

- In step again after Home and back; the phone's screen off (needs the phone's `TvService`); phone and TV not in the partner's room at
  the same time; a TV that disappears is gone for the partner after 15 seconds.
- Pinned messages between TV, phone and partner, in both directions (`SamePin` in `OwnTv.kt`).
- TV and partner closer than a quarter of a second apart with the phone in between (`OwnTv.keepUp`).
- A direct partner without the movie gets it without a question.
- Subtitles and sound language (`Languages.kt`), "Ends at", previews on the time bar (`Previews.kt`).
- "Are you still watching?" after 90 minutes (`StillThere.kt`) and the goodbye screen.
- The phone's remote goes on after its movie list was open, and the list fills by itself (`TvPages.kt`).
- Subtitles in tall scripts aren't cut off.
- The partner's movie is saved on this TV while it's watched, if there's room (`KeptMovie` in the phone app).

For the sleep question with short times: `adb shell setprop log.tag.KetChiSleep DEBUG` (20 seconds, then 10).

- Arrow keys from the phone's remote (`MainActivity.press`), and "Watching together" when only the phone sees the partner (signal `together`).
- Damaged files (`Mended`, `WholeFile` from the phone app): the movie goes on behind a damaged part, for both, with a short note, and says when
  only a part of it is here. Android on the Xiaomi claims that a half finished download is whole, so `Movies.partHere` also looks at a
  hundred places in the file. For The Cat in the Hat that gives about 37 of 100, though only 17% is really there.
- The sky slowly takes the colour of the moment (`Sky.kt`, `SkyColour` from the phone app).

**Still missing:** a movie from this TV to the partner with the phone in between (needs a new function in `rust/android`).

## What version 1 does

1. The viewer opens KetChi on the TV and connects their own phone once, with a QR code or 8 letters, and three pictures to
   compare.
2. They choose a movie: on the TV or a USB stick, on their phone, or on their partner's phone.
3. The TV plays it in step with the partner. Play, pause and jumps on either side happen on both.
4. The phone stays in the viewer's hand: camera, microphone and call are there, as most TVs have neither.
5. Nobody waits: a movie starts at once, and the partner can join at any moment, at the same spot, without stopping it.
6. **No typing with a remote.** One row has the reactions and three messages: "Wait for me", "Pause a second?" and "I'm here".
   A message is pinned, with a pin beside it, until one of the two takes it down: up from the buttons, then OK.

Not in version 1: calls on the TV itself, drawing, planning dates, the shared movie list, typing, voice messages.

## How a TV joins: an extra screen of one person

The TV is paired with **the viewer's own phone**, not with the partner.

Why not as a full partner device, which the code could almost do today?

- KetChi remembers exactly one partner (`Saved.partner` in `rust/link`). If the partner's phone paired with this TV, that
  would **replace the connection between the two phones**, and the messages would have nowhere to go.
- A room has two places (`join` in `rust/relay`). A TV as a third one would find it full.
- The partner far away shouldn't have to do anything because someone bought a TV.
- A TV is often shared by a family. It should know as little as possible: no chat, no partner's key.

So the phone stays the partner, and lends the TV its place while a movie is on. The partner's phone needs no change, and
neither do the rules of the room.

    partner's phone  <-- as today -->  viewer's phone  <-- new, usually the home Wi-Fi -->  TV

The TV shows the code and the phone scans it, because typing on a TV is slow. The address is `ketchi://tv/CODE`, on purpose
not `ketchi://pair/CODE`: today's phone app would take that as a new partner. "Forget this TV" belongs on the phone.

## What the shared code needs first

This was the plan before `Live.kt` and `OwnTv.kt`. The main session chose another way for 1 and 2: the TV hosts a room of its own, and the
phone stands between that one and the partner's. Points 3, 5, 6 and 7 still describe what is wanted.

1. **A second kind of connection in `rust/link`,** kept in its own file, so a TV can never take the partner's place. Today
   whoever shows the code also runs the relay. Here it has to be the other way round: the TV shows the code, but its requests
   go to the phone, which passes them to the couple's room.
2. **The phone and the TV under one `clientId`.** The relay would take them as one person, but both ask for call signals
   (`receive_signals` in `rust/client`), and whoever asks first would take them from the other. The TV must not ask. While the
   TV plays, the phone must not report a movie (`opened`) or leave the room.
3. **Movies through the phone:** partner to phone to TV, and the phone's own movies to the TV. The first uses the phone's
   internet and battery, so its speed has to be measured.
4. **Messages through the phone's `Post`,** so they keep their order and appear in the phone's chat.
5. **Watching alone, and joining later.** The relay only lets a movie play when both are ready (`both_ready` in `act`, `rust/relay`).
   It has to run for one, and whoever comes later follows it.
6. **Sending the movie without asking.** If the partner doesn't have it, it goes to them as soon as their KetChi requests it, on
   Wi-Fi or mobile data; the user decided this. The phone asks first today (`askToShare`). Only the paired partner may get it.
7. **Pinned messages** exist already: `Party.pin`, `unpin` and `pinned`. Either side can take one down.
8. **All kinds of devices.** The user wants the TV to work with KetChi on Android, macOS, Windows, Linux, iPhone, iPad and in a
   browser. So nothing between them may depend on Android, and everything goes through the shared Rust code. A browser probably
   needs its own way in; that belongs to the web session.
9. **In the phone app:** "Watch on a TV" in the settings, the `ketchi://tv/` link, and staying awake while the TV plays.

## What is reused, and what should move to a common module

- **Reused now:** `QrCode.kt`, read directly from the phone app when the TV is built. The logo, icons and colours are copies.
- **Should move to a `common` module,** when the phone app isn't being changed: `Native.kt`, `Party.kt`, `PhoneLink.kt`,
  `PartnerMovie.kt`, `MovieServer.kt`, `VlcPlayer.kt`, `SubtitleFile.kt`, `QrCode.kt`, the colours and the logo.
- The Rust code already builds for both kinds of processors that TVs have.

## Look and motion

Follows the phone app: its night and day sky, buttons, icons, words, soft subtitles, time bar, and `LoaderView`, the one shape
that melts between play, pause and loading. That file is the phone's own, read when the TV is built.

- **Screens hold still.** Title, buttons, subtitles and time each have a place in the player that nothing else uses. Subtitles are
  always in the same one, wherever the file wants them.
- **Small movements** (`Motion.kt`): what the remote is on comes nearer and gives way when pressed, icons swing, hearts beat, the
  bunny blinks. One screen recedes before the next settles; into and out of a movie it goes through black.
- **Settings**, from the round button on the first screen: dark or light (`Theme.kt`, `values-notnight`), and normal or
  performance. In performance mode nothing moves. TVs with very little memory start with it. The player is dark in both looks.

## Made for slow TVs

- Ordinary Android screens without a big toolkit. The sky is a finished picture, and nothing is painted behind a movie.
- The TV's own video chip does the work. At most about 24 MB of the movie waits in memory.
- Movie pictures are small and loaded one at a time, only for what is on the screen.
- Files are read in larger pieces (`BigReads.kt`).

Measured on that TV with the small version; late pictures of all that were drawn:

| | Normal | Performance |
|---|---|---|
| Moving between buttons | 0 of 32 | 0 of 5 |
| Changing screens | 6 of 89 | 3 of 11 |
| Scrolling the list | 1 of 69 | 1 of 61 |
| Player and its buttons | 4 of 171 | 1 of 19 |
| Memory | 123 MB | 111 MB |

It opens in 0.3 to 0.5 seconds. That TV has Android's animations set to half their time, so elsewhere they take twice as long.

## Reactions

They rise from the middle of the bottom and spread to the far left and right, as the user asked, because a TV has no camera picture to
rise around. For the same reason they have no words. `Reactions.kt` follows `fanOut` in the phone's `ReactionsView.kt`, with larger
pieces. Each kind is painted once and then only moved, as cheap TVs are slow. In performance mode one picture appears and goes. In the
player the buttons make room for them, unless the movie is paused. Measured with four reactions over a clip: 427 pictures, none late.

## Subtitles in every script

On paper, not looked at on the TV: Android's own fonts are mostly Noto and cover the scripts that subtitles usually come in, among them
Arabic, Hebrew, Devanagari, Bengali, Tamil, Telugu, Kannada, Malayalam, Gujarati, Gurmukhi, Odia, Sinhala, Thai, Lao, Khmer, Burmese,
Georgian, Armenian, Ethiopic, Tibetan, Chinese, Japanese and Korean. Two gaps:
- **TV makers may leave fonts out** to save space. `adb shell ls /system/fonts /product/fonts` shows what a TV has.
- **Urdu** is readable, but in the Arabic style (Naskh). Many readers expect Nastaliq: Noto Nastaliq Urdu would be the one to add.

Proposal: add no font until a device is found that lacks one.

## Bugs found on the TV

| # | Bug | |
|---|---|---|
| 1 | The bunny's eyes were invisible on the dark sky | fixed |
| 2 | The words on the chosen movie were white on white | fixed |
| 3 | Left at the end of a row jumped into another row | fixed |
| 4 | "Sent" covered the heart | fixed |
| 5 | In the player, the remote couldn't choose a message | fixed |
| 6 | File names full of dots broke in the middle of words | fixed |
| 7 | After Home and back, a paused movie didn't show that it was paused | fixed |
| 8 | At the start of a movie the buttons stayed until a key was pressed | fixed |
| 9 | A 4K film took 6.3 seconds to open | fixed, 1.0 second |
| 10 | A movie without sound would have been reported as unplayable (found while reading, before the test) | fixed |
| 11 | The buttons on the first screen didn't line up with the words | fixed |
| 12 | In the light look, cards were white on white | fixed |
| 13 | Coming back to the list lost the place in it | fixed |
| 14 | The "say something" icon was tiny | fixed |
| 15 | A film that isn't completely downloaded was blamed on the TV | fixed, it says so now |
| 16 | Subtitles of two lines nearly touched the play button | fixed, looked at again |
| 17 | A damaged film closed, or searched forever, at a big gap | fixed in the shared `Mended.kt`, plus a way out after 5 seconds in the player |
| 18 | Whoever joined could stop the one already watching | fixed: whoever comes later follows and sends nothing |
| 19 | A partner's movie that never came left a black screen | fixed, it says why after 12 seconds |
| 20 | Nothing was said when the partner left | fixed |
| 21 | Two quick Backs left KetChi | fixed, a second Back within 1.5 seconds is ignored |
| 22 | The TV spoke of a phone when the partner used a browser | fixed |
| 23 | "On this TV" and "From your partner" nearly touched | moved apart |
| 24 | A download that broke off went on without a picture after its end | fixed, it stops and says so |
| 25 | Short holes were skipped without a word | fixed |

Also seen, not a bug of ours: on this TV, screenshots of a 4K film show a dark area instead of the picture, so the measurements
above come from the player. Nobody has looked at the picture and listened to the sound yet.

## Not tested

- The picture and sound of a film with human eyes and ears. The TV's volume was at 0.
- A real remote. The keys were sent from the computer.
- USB sticks, long lists of movies, refusing the permission, and turning the TV off during a movie.
- Older or weaker TVs (Android 11, 1 GB of memory), and languages written from right to left.
- Formats this TV can't play. The phone app then uses VLC; the TV has no such help yet, and says that it can't play the file.

## Open questions

- Is an extra screen of your own phone the right idea? (Recommended, see above.)
- Should messages from the partner appear on the TV? Others in the room could read them. Suggestion: only hearts, unless
  switched on.
- VLC on the TV as well? It plays more files, but makes the app much bigger.

## Build and try

    ./gradlew :tv:assembleDebug
    ./gradlew :tv:assembleRelease    # small and fast; signed with the test key, not for publishing

To see what the player does: `adb shell setprop log.tag.KetChiTV DEBUG`, then `adb logcat -s KetChiTV`.
