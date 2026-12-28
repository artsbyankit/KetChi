# Bugs

Found while testing. A bug counts as fixed only once the check that found it passes.

| # | Bug | State | Checked by |
|---|---|---|---|
| 1 | "Connecting…" could stay up for 10 seconds | Fixed | `connecting_is_quick_even_if_the_movie_opens_first` |
| 2 | Subtitle folder picker opened in the wrong place for movies picked from "Recent" | Fixed | On the phone |
| 3 | The loader was hidden behind the player's buttons | Fixed | On the phone |
| 4 | Changing to dark mode did nothing while KetChi was open | Fixed | On the phone |
| 5 | The subtitle menu was a square grey box | Fixed | On the phone |
| 6 | Dark clock on a dark bar after changing mode during a movie | Checking | On the phone, repeated |
| 7 | "Share" and "Not now" were almost invisible | Fixed | On the phone |
| 8 | A phone waiting for a streamed movie pulled the partner back to its own place | Checking | `waiting_for_a_streamed_movie_keeps_the_partners_place` |
| 9 | KetChi said the partner wanted to stream when they didn't | Fixed | On the phone |
| 10 | Files Android can't show played with sound but a black picture: VLC was never asked | Fixed | `vlc-test.mov` on the phone |
| 11 | Two cards were too short for their text | Fixed | On the phone |
| 12 | Long lists would stick out of the sheet's round corners on Android 11 | Checking | Android 11 |
| 13 | The clock sat on a plain white strip above inner pages | Fixed | On the phone |
| 14 | The logo faded into the gradient | Fixed | On the phone |
| 15 | With VLC, the picture stayed black for about 8 seconds after the first play | Fixed | `vlc-test.mov` on the phone |
| 16 | The volume bar covered a message from the partner | Fixed | On the phone |
| 17 | Rejoining showed the partner's old message again | Fixed | `a_message_reaches_only_the_partner` |
| 18 | With VLC, a finished movie couldn't be started again | Fixed, not tried again since | On the phone |
| 19 | With VLC, the picture didn't follow a jump while paused | Fixed | On the phone |
| 20 | Calls always sent 1080p, whatever quality was chosen | Fixed | On the phone: 720p, then 1080p |
| 21 | In dim light the front camera slows to about 25 pictures a second to stay bright | Open | On the phone |
| 22 | The clock bar stayed over the movie after a pop-up | Fixed | On the phone |
| 23 | With VLC, a streamed movie that paused to load didn't go on by itself | Fixed | `vlc-test.mov`, streamed |
| 24 | A streamed movie began where the last streamed movie had stopped, even past its end | Fixed | Two streamed movies in a row |
| 25 | Closing KetChi while VLC streamed a movie could leave the phone unable to open KetChi until a restart | Fixed | Force-stop during a streamed `vlc-test.mov` |
| 26 | Short clips buried the movies in the list | Fixed | On the phone |
| 27 | The delete question was cut off when the screen turned upright | Fixed | On the phone |
| 28 | A streamed unusual file took over 20 seconds before VLC even began | Fixed, now about 7 | On the phone |
| 29 | Fill cut off the subtitles | Fixed | On the phone |
| 30 | Fill may cut off subtitles in files that VLC plays | Open | From the code |
| 31 | Subtitles looked plain and boxy | Fixed, four looks and three sizes | On the phone |
| 32 | After the movie, the call stayed in its small corner | Fixed, it fills the screen | On the phone, with a pretend partner |
| 33 | Subtitles lay over the timeline while the controls showed | Fixed | On the phone |
| 34 | The clock bar could stay over the movie after a pop-up | Fixed, not seen again | On the phone |
| 35 | In Fill, the partner's window covered the buttons at the top | Fixed | On the phone |
| 36 | Subtitles went missing when Start was pressed before they were found | Fixed, not seen again | On the phone |
| 37 | The chapter marks were bright yellow | Fixed | On the phone |
| 38 | The feelings in the message list looked washed out | Fixed | On the phone |
| 39 | Subtitles inside a downloaded video didn't show by themselves | Fixed | On the phone, with a YouTube video |
| 40 | A call nobody answered rang until someone hung up, also after the partner had left | Fixed, ends after 45 seconds | On the phone |
| 41 | Refusing the microphone while a call came in left both waiting | Fixed | From the code |
| 42 | A call that never connected said nothing | Fixed, says so after 45 seconds | From the code |
| 43 | The camera button said "on" when KetChi may not use the camera | Fixed | From the code |
| 44 | Choosing or deleting a movie at the wrong moment could stop the first screen from updating | Fixed | From the code |
| 45 | Connecting a keyboard or changing the text size closed the movie | Fixed | From the code |
| 46 | A movie date from days ago kept showing | Fixed, gone after 5 hours | From the code |
| 47 | A date could be set in the past | Fixed | From the code |
| 48 | Requests for face pictures piled up while the partner's video stood still | Fixed | From the code |
| 49 | The same pinned words, sent again, could stay hidden | Fixed | From the code |
| 50 | With animations turned off, one tap on "Hold to delete" deleted the movie | Fixed | On the phone |
| 51 | A new movie could begin where the last one ended | Fixed | Automatic test and on the phone |
| 52 | A movie could start playing in KetChi while its owner was in another app | Fixed, it pauses for both | On the phone |
| 53 | A call went silent as soon as KetChi wasn't on the screen | Fixed, with a notification that leads back | On the phone |
| 54 | The camera stayed off for the whole call if the partner answered while KetChi wasn't on the screen | Fixed | On the phone |
| 55 | "Not now" to sharing a movie left the partner waiting for good | Fixed, asks again after a minute | From the code |
| 56 | A second ring right after the first one was refused by itself | Fixed | On the phone |
| 57 | Leaving during a call could leave the partner on "Connecting again" | Fixed | On the phone |
| 58 | A movie without a stored length never got past "Connecting" | Fixed | From the code |
| 59 | With animations turned off, messages and the photo heart vanished at once | Fixed | Messages on the phone |
| 60 | Answering a call question after the party was over could crash KetChi | Fixed | From the code |
| 61 | Another app on the phone could crash KetChi while VLC streamed a movie | Fixed | From the code |
| 62 | The call could get stuck over the whole screen when it was being dragged | Fixed | From the code |
| 63 | Opening KetChi from the recent apps could bring back an earlier movie | Fixed | From the code |
| 64 | A wrong TURN address on the server crashed every call | Fixed | From the code |
| 65 | Chapters were missing after coming back to a streamed movie | Fixed | From the code |
| 66 | Subtitles inside a movie used the file's own font | Fixed | On the phone |
| 67 | Going back from "Your code" didn't cancel it, so "Type their code" couldn't be reached from the settings | Fixed | On the phone |
| 68 | The page about the connection kept showing an old state | Fixed | From the code |
| 69 | Right after pairing, KetChi still asked to invite the partner | Fixed | On the phone |
| 70 | With the partner away, KetChi said they were choosing a movie | Fixed | On the phone |
| 71 | The page for typing a code named a button that no longer exists | Fixed | From the code |
| 72 | "App not installed" on an Oppo with Android 12 | Checking: that phone was full; a smaller download, older signatures and 32-bit support added | On that phone |
| 73 | "Start watching" before connecting asked for a server's address | Fixed | On the phone |
| 74 | After sending the code from another app, the partner might not find this phone | Fixed | On the phone |
| 75 | If the connection couldn't start once, it stayed off until KetChi was restarted | Fixed | From the code |
| 76 | Moving to a new phone copied the pairing key and messages | Fixed | From the code |
| 77 | After a movie was deleted, KetChi could choose another video that got its address in Android | Fixed | On the phone |
| 78 | Packing the libraries made KetChi take 119 MB once installed instead of 85 | Fixed | From the file |
| 79 | Messages could get lost or arrive twice around a dropped connection | Fixed: each one gets a receipt | From the code |
| 80 | After the hosting phone restarted KetChi, the other one needed up to 32 seconds to notice | Fixed, now 3.5 seconds | Two pretend phones |
| 81 | The subtitle button was off when no subtitles were found, so none could be chosen | Fixed | From the code |
| 82 | The player preferred subtitles inside the movie to the file someone chose | Fixed | From the code |
| 83 | A failed copy of subtitles on a full phone deleted the old ones | Fixed | From the code |
| 84 | An old copied code made it impossible to type another one | Fixed | From the code |
| 85 | "Make room" could delete another video that had got the same number | Fixed | From the code |
| 86 | The shrunk build left out a part that video calls need, so every call crashed | Fixed | On the phone |
| 87 | Messages stopped arriving after KetChi had opened its screen twice | Fixed | On the phone |
| 88 | A movie could land on the shared list twice | Fixed | On the phone |
| 89 | The sky on the first screen kept moving behind other pages and used battery | Fixed | On the phone |
| 90 | Calls always filmed in 1080p with 60 pictures a second, even for the small window | Fixed | Measured on the phone |
| 91 | For a movie on the phone itself, the player kept up to 140 MB ready | Fixed: 32 MB | Measured on the phone |
| 92 | A check ran ten times a second even without a movie | Fixed | From the code |
| 93 | Screen sharing sent 74 pictures a second instead of 24 | Fixed | On the phone |
| 94 | Voice typing said "Microphone in use" during a call | Fixed | On the phone |
| 95 | The bunny's blink repainted the first screen 120 times a second | Fixed: a quarter of the power | Measured on the phone |
| 96 | A download that broke off ended at the first hole | Fixed: KetChi steps over it and tells how much is missing | On the phone |
| 97 | After a lost network the two devices could be up to a second apart | Fixed: 0.1 seconds | Measured on the phone |
| 98 | Without a network of its own, the phone said the partner was gone | Fixed | From the code |
| 99 | Right after someone left the movie, the partner could still read "Watching together" | Fixed | Two pretend phones |
