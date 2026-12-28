# Test rounds

Every device has the same version. A round tests every pair in both directions, as two people who are far apart. During a
round problems are only written down. They are fixed together for the next version, and then the whole round starts again.

## Round 1, version 0.1.6

Pairs: phone and phone, phone and TV, phone and browser, TV and browser, browser and browser, TV and TV.

For each pair, from both sides: connect, play, pause, jump, message, pinned message, reaction, the movie only on one side,
leaving and coming back, losing the network, a call where both can, saying goodbye.

| # | Pair | What happened | State |
|---|---|---|---|
| 1 | Browser and browser | Can't connect: one side has to be a phone or a TV, as a browser can't host the room | known before |
| 2 | Browser and others | Movies can't be streamed to or from a browser, as the way through the helper is too slow | known before |
| 3 | TV with its phone, and a partner | The movie is on the TV only, and the partner does not have it: they get no answer, as the phone cannot pass it on yet | fixed in 0.1.7 and tested by the main chat: 11 MB from the TV through the phone over 5G to the partner in 4.7 s, the same to the last byte |
| 3 | TV alone | The Cat in the Hat (7% there): after the damaged spot it searches for 38 seconds and then closes the movie, without "The rest of this movie is missing" | fixed in 0.1.7 and tested: it plays on after every damaged spot and reaches the goodbye screen |
| 4 | Phone alone | `partThere` may take a half downloaded movie for a whole one, as Android hides empty places from apps. The TV samples 100 places instead (`Movies.partHere`) and gets it right | open, to be checked on the phone |
| 5 | TV and anyone | Someone who joins at 0:00 may stop the one who has been watching, as both send their state. The web only sends if the viewer did something while alone. The same rule should hold everywhere | TV: fixed in 0.1.7, tested with the browser in both orders. `OwnTv.kt` has the same rule, not tested on the phone |
| 6 | TV and browser | The movie is only in the browser: opening "The movie on their phone" on the TV shows a black screen without a word once the buttons hide after 4 seconds, and the browser says nothing about being asked. The TV should not offer it, or say why it does not come | TV: fixed in 0.1.7 and tested, it says why the movie does not come. Browser: "Your partner is opening the movie…"; web 0.1.7 says that it can't send the movie |
| 7 | TV and browser | KetChi on the TV vanishes without a goodbye (force-stop): the browser played on for at least 24 seconds and said nothing. Playing on may be right now that nobody has to wait, but it should say that the partner is gone | fixed in web 0.1.7: "Your partner is gone. The movie goes on, and they can come back any time." |
| 8 | TV and browser | The TV talks of a phone when the partner uses a browser: "Is this your phone?", "Phone connected", "The movie on their phone" | fixed in 0.1.7 and tested |
| 9 | TV and browser | In the browser the ready-made messages are only sent, not pinned. The user wants them pinned until someone takes them down, as on the TV. Its pinned message also has no pin sign and no x | fixed in web 0.1.7 |
| 10 | TV and browser | "Pin this" and then a ready-made message in the browser sends it unpinned and says "Write something first" | fixed in web 0.1.7 |
| 11 | TV and browser | After Join them, the browser shows its first picture and "Connecting…" for about 4 seconds before it follows the TV | fixed in web 0.1.7: the clock and the room are asked at once |
| 12 | TV and browser | On the TV, Back from a movie opened with "Carry on" leads to the first screen, and another Back leaves KetChi. Easy to do by accident | fixed in 0.1.7 and tested: a second Back within 1.5 seconds is ignored |
| 13 | Browser and phone | Video call without a picture: with H.264, which phone and web prefer, Safari 27.3 on this Mac and a fresh Firefox send no pictures at all. The call connects and stays black. VP8 works in both. Perhaps an iPhone is fine, but a call has to change to VP8 by itself when no picture goes out | fixed in web 0.1.7: it first tries in secret whether H.264 works, else VP8 |
| 14 | Browser and phone | Firefox: closing the page during a movie sends no goodbye, so the phone notices only after 15 seconds (both times measured). Chrome: 0.1 to 0.2 seconds | fixed in web 0.1.7, now 0.1 s |
| 15 | Browser and phone | After Play or joining, the two can be 0.3 to 0.6 seconds apart, and it takes 10 to 15 seconds to get below 0.15 (seen once in Chrome, once in Firefox, with three browsers running at once) | fixed in web 0.1.7: one small jump instead of a slow chase, and the clock is measured again and again |
| 16 | Browser and phone | After connecting, it takes 5 to 13 seconds until the browser says that the partner is online | fixed in web 0.1.7: asks every 2 seconds until the partner is there |
| 17 | Browser, iPhone simulator | With the keyboard open, Safari moved the page up, and the chat's title and close button were gone | fixed in web 0.1.7 |
| 18 | Browser, iPhone simulator | A white strip above a dark movie; a note over the countdown; the demo label over the camera button | fixed in web 0.1.7 |
| 19 | Browser with Safari | After a call that ended at the wrong moment, every later reaction and sign could be stuck, as Safari never answers for a closed connection | fixed in web 0.1.7 |
| 20 | Browser, iPhone simulator | The page crashes as soon as the connection starts. The smallest WebAssembly program with an indirect call (63 bytes) crashes there too: a fault of the iOS 26.3 simulator on Intel Macs. Pairing can't be tested there, only on a real iPhone | not ours, a real iPhone has to show it |
| 21 | Browser and phone | After a click on Video call, the space key turned off the camera instead of playing or pausing | fixed in web 0.1.7 |
| 22 | Browser | The hearts on the goodbye screen looked faint, as if under its dark layer | fixed in web 0.1.7 |

### TV and browser, round 1: what works

Tested on the Xiaomi TV and in the built-in browser on the Mac, with the same 3-minute clip on both, over the home network.

- Connecting with the TV's code; the three pictures are the same.
- The TV starts alone and the browser joins: the TV doesn't stop, and the browser lands within about 0.3 s.
- Pause and play from the TV reach the browser in 0.4 to 0.5 s; from the browser they reach the TV within half a second. Jumps from both sides.
- Hearts, messages, pinning and taking down, in both directions.
- Home on the TV and back: paused for both, then in step again. TV force-stopped and opened again: it carries on where the browser is.
- The browser closes the movie and joins again while the TV plays on.
- The goodbye screen on both, and Watch again from the browser starts both. No crash on the TV.

Not tested: video call, losing Wi-Fi (it would cut the test's own connection to the TV), sound, subtitles, long films, "asleep", Watch again from the TV.

### TV and browser, round 2, version 0.1.7: what works

Same TV, same clip. The browser page was the one from 09:22.

- Connecting again after disconnecting on both sides, with the new wording and the same three pictures.
- The movie is only in the browser: the TV keeps moving, says "Waiting for your partner…" and then why the movie doesn't come.
- Joining in both orders. Nobody who was already watching was stopped or moved.
- Leaving: the TV says that the partner is gone, and plays on.
- Pause and play from the TV, a jump from the browser, a heart on the TV, a smiley on both, a message pinned on the TV and taken down in the browser.
- Home on the TV and back: paused for both, still connected, and the pinned message is still there.
- The goodbye screen on both. Dark and light look, normal and Performance mode. No crash.
- Memory: 24 movies opened and closed in a row reached 285 MB. Most of the ordinary memory is given back after some seconds of quiet, and
  6 more movies then added less than 5 MB. The rest is Android's own cache for drawing. Whether it settles over a whole evening is not known.

Not tested: "asleep" between TV and browser with 0.1.7, a real phone with the TV, video calls, losing Wi-Fi, sound, a long film for two.

Added after this round: with a browser as the partner, "From your partner" says that a browser can't send a movie (tested). A jump into the
big gap of The Cat in the Hat goes on after it and reaches the end (tested with the faster search). `OwnTv.kt` passes the TV's movie on to
the partner (row 3), see there.

Damaged files with the repair from 10:16, on the TV alone:

- A download that broke off (the first 260 MB of a 4K film) opens after about a second, and jumping works.
- Where such a file ends, the player kept counting without a picture until the movie should have been over. Fixed on the TV: it stops and says
  that the rest is missing. The phone's code looks as if it does the same, not tested there.
- A hole of 7 seconds: skipped, with a note, both the first time and when the player gets across by itself.

### TV with a partner's movie, and the new browser version (11:03 to 11:09)

In a second copy of KetChi on the TV (`-PtvTest`), so the pairing with the phone stayed.

- A pretend partner on the Mac sends a movie; both are in step, and the movie is saved on the TV.
- "Carry on" with that movie after a restart: with the partner there, and without them, as all of it was on the TV. It opens paused at the same second.
  Not tested: a partner's movie of which only a part has arrived.
- Browser: joins the TV in about a second and stays in step. It pins a ready-made message, and the TV takes it down for both.
- After the TV left the movie, the browser said "Watching together" again. The leaver's own open poll had brought them back (rust/client). Fixed;
  tested at 11:20 with the libraries from 11:16: 0.6 seconds after the TV leaves, the browser says "Your partner is gone", and it stays that way.

### TV, last round before the release, with the user's five real movies (12:15 to 12:30)

- Bunny texts fit on the first screen, in the list, the player, the messages and the goodbye.
- The time bar: "down" goes there, left and right move through the movie, OK jumps. The small picture is right above the knob, also at both ends.
- Fit, Fill and Stretch, measured on a 2.4:1 movie. Remembered for the next one.
- Subtitles beside the movie and from a subfolder ("Subs/2_English.srt"), without a new permission. Not tested: folders above the movie, .vtt.
- "Hop back in" with a pretend partner: they waited at 0:00 and were brought to 1:03. A partner's movie that is whole here opens without waiting.
- All five movies open and play without an error (H.264 and H.265, 720p and 1080p).

Not tested: the phone between TV and partner with the newest `OwnTv.kt`, a real second person, sound by ear.

### Phone and browser, round 1: what works

Tested on the Pixel ("KetChi test") and in the built-in browser on the Mac, with the same 20-second clip on both.

- Connecting with the phone's code; the three pictures are the same. The browser sees at once when the phone picks another movie.
- "You're both ready" on both, the countdown, play from the browser, pause at the same second, play from the phone, starting again after the end.
- A heart and a message from the phone; the message says "Delivered" and shows in the browser.

Found on the phone, and already fixed in 0.1.7:

- The first screen repainted 120 times a second because of the bunny's endless blink animation: 65% of a core. Now 17%, with the moving sky.
- The sky's clouds had hard edges on the phone's graphics chip.
- It offered a partner with a browser to "watch it straight from your phone".

Not tested in this round: a call between phone and browser, phone with two real people, the phone's own TV with 0.1.7.

### Browser and phone, round 1: what works

Tested with the Rust `phone` example and a pretend partner on the same Mac, through iroh's helper: the web version in Chrome's engine, Safari's
engine (WebKit in a window of its own) and Firefox, each playing against its own phone. It can be repeated with `ketchi/web/test/round.mjs`.

- Connecting: a wrong code, No on the phone, then Yes. The pictures are the same on both sides.
- Messages both ways, hearts, a letter sent twice; date and shared list from both sides.
- The browser starts alone, and the phone joins where it is. Play, pause and jumps from both sides, usually less than 0.12 s apart.
- Pinning, taking down, feelings and subtitles, in both directions. Unknown signs and letters from a newer phone do no harm.
- Leaving and coming back from both sides, "asleep" in both directions, the end, and Watch again.
- The phone is cut off for 17 seconds: the browser says "Connecting…" and plays on; 6 to 8 seconds after that note they are in step again.
- Calls from both sides, refusing, hanging up, camera and microphone off: Chrome completely. Firefox showed no picture in the first call, but in
  the second. Safari's engine connected, but showed no picture.

Not tested: the real Android app, a real iPhone or iPad, a real camera, the browser losing its own network, long films, voice messages, and in Firefox
the phone asking for the movie.

### Phone, round 2, version 0.1.7: what works

Tested on the Pixel ("KetChi test").

- The softer sky. "Ends at", the picture on the time bar, the list at the side, always light and back, also after a restart.
- A movie that broke off while downloading, with a hole in it: "Only 90% is on this phone", then it plays up to the hole, says "Skipped 18 s", goes
  on with sound and subtitles in step, and jumping works.
- Watching alone, and a browser joins where the phone is (less than half a second apart). Nothing stops for it. When the browser leaves, the phone
  plays on.
- The goodbye screen with hearts, and "Watch again" for both.
- A video call from the browser: ringing, the rear camera, both pictures, camera off and on, the movie beside it, hanging up on the phone.
- Twelve seconds without any network: both play on, and they are together again by themselves.

Found and fixed in this round:

- After a lost network, phone and browser were 0.9 s apart. The room's clock ran on Android's time of day, which jumps when the phone gets the time
  from its network again. Now it runs on a clock that never jumps: measured again,
  0.1 s.
- Without a network of its own the phone said "Your partner is gone". Now it says that this phone is offline.

- A download that broke off has no table of contents. The player gave up, VLC took over and stopped at the hole with "The end". Now KetChi writes
  a new table for the player, and the file stays as it is.
- The player can cross a short hole by itself. Then nobody was told, and a partner could have pulled it back.

Looked like a bug, but isn't: a movie opened in the second after an update gets lost, because Android restarts an open app that was updated.

### Phone, round 3, version 0.1.7, over 5G: what works

- "Carry on" after leaving in the middle and restarting: opens paused at the same place.
- Eleven and fifteen seconds without any network: the movie plays on, and both are in step again (0.1 s, some seconds after coming back).
- "Are you still watching?", in a test version that asks after 12 seconds: asks, a tap only answers, no answer pauses and says where.
- Where a broken-off file ends, the phone pauses and says that the rest is missing.
- TV as the phone's second screen, with a browser as the partner: play, pause and jump from phone and TV, a heart from the browser.

- The movie only on the TV: the partner asked for it and got it through the phone over 5G, 11 MB in 4.7 s, the same to the last byte.

Open: "Carry on" with the partner's movie, what the phone says when it is offline for
longer than 15 seconds, and whether the leftover files are really gone.

### The finished 0.1.7 with a partner who still has 0.1.4

Tested with a pretend partner built from the source of 0.1.4: connecting directly, a message, a jump, play and pause, less than 0.2 s apart.
Not tested: a video call between the two versions, and an update of a phone that is already connected.

"Forget this connection": the connection goes, the messages stay if you say so, and the forgotten partner can't get back in.

### Phone, last open tests of 0.1.7, over 5G

Worked: watching the partner's movie from their phone while it is kept (the copy is the same to the last byte); thirty seconds offline, with the
right words, and together again; the cache after closing (0.8 MB); a call with a partner who sends the messages of older versions; subtitles from
"Extras/Subs" next to the movie's folder, English before German.

Found and fixed, then tested again: "Hop back in" waited for the partner although their whole movie was already here; it went back to the start when
the partner was already waiting there; and "Two bunnies, all ready" while the other one was away.

Not tested: the widget, "Update available" with a real update, and a film of several gigabytes from the partner's phone.

### The last test before 0.1.7: TV, phone in between, partner waiting

"Hop back in" on the TV at 1:47, connected through the Pixel, while a pretend partner waits at 0:00: the partner comes along to 1:47.

### After 0.1.7: the last three open tests on the Pixel

- "Update available": a test version that calls itself 0.1.6 finds 0.1.7 on GitHub, shows the button, and the browser downloads the right file. By itself
  KetChi looks once a day; "Look for a newer KetChi" under "About KetChi" looks at once.
- The widget: shows the date, opens KetChi with a tap, changes at once when the date is removed.
- A 4K movie of 5.2 GB from the partner's phone: starts at once, a jump into a part that isn't here yet works, whole after two and a half minutes over
  the USB cable, the same to the last byte. A phone call in between paused it for both.

Found and fixed for 0.1.8: long file names pushed the last button off the first screen.
