# Privacy

KetChi has no accounts, ads or tracking. Whoever makes KetChi receives nothing from your phone.

## What stays on your phones

- **Messages, voice messages, your shared list, movie dates and the connection to your partner** are in KetChi's own storage on both phones. Updates keep
  them. Uninstalling KetChi or clearing its data deletes them from that phone. Android's cloud backup leaves them out, and so does
  moving to a new phone: connect again there with a new code.
- **Photos you take during a call** are in the album KetChi on the phone of whoever took them. If a photo app on that phone
  backs up your albums, it may back these up too.
- **Calls** aren't recorded. KetChi looks for faces and movement on the phone itself to place the picture.

## What your partner's phone gets

Your time zone, the date you plan, the name, length and size of your movie with a fingerprint to compare the files, whether
you have KetChi open, your messages, voice messages, shared list, drawings and subtitles, and the call. If their
phone doesn't have the movie you are watching, it gets that too, without asking you, also over mobile data. Their phone keeps
the movie if it has enough room. You can also send a movie ahead; that one only comes if they say yes. If you share your screen, they see everything on it until you stop, notifications too. All of it is
encrypted on the way. The connection between the phones uses keys that a future quantum computer couldn't break either;
the picture and sound of a call use the encryption that is usual for video calls.

## What others can see

- **To find each other,** the phones use the free public servers of [iroh](https://iroh.computer), run by its makers,
  number 0. These see both phones' internet addresses. If a direct connection isn't possible, they also pass on your data,
  encrypted, so they can't read it.
- **To start a call,** each phone asks a Cloudflare server (`stun.cloudflare.com`) for its own internet address.
- **To see whether there is a newer KetChi,** the app asks GitHub once a day. GitHub sees your internet address, as with any
  website. Nothing about you or your movies is sent.
- **If you look for subtitles online,** [OpenSubtitles.com](https://www.opensubtitles.com) sees the name of the movie, a number worked out
  from the file, the language and your internet address. KetChi only asks them when you tap the button.
- **Your partner's phone** and your internet providers can see that the two phones are connected, as with any call.

If someone gives you the address of a KetChi server to use instead of pairing, whoever runs it can read your messages and
dates. Pairing doesn't use such a server.

## KetChi in a browser

On iPhone, iPad and laptop, KetChi is a website. There is no account, no tracking and no cookie here either, and
whoever makes KetChi receives nothing from you.

- **What stays in your browser:** your messages, voice messages, secret notes, shared list, settings, the connection to your
  partner, and where you stopped in your last movies. Deleting the website's data deletes all of it. Safari may do that by itself after
  7 days without a visit, unless KetChi is on your Home Screen.
- **Other pages at the same address:** KetChi shares its web address with other pages by the same author. Browsers let pages at one
  address read each other's data, so those pages could technically read what KetChi keeps.
- **Your movie** is played from your device. It isn't uploaded anywhere.
- **What your partner's phone gets** is the same as from another phone, except the movie: a browser can't send it.
- **Where the page comes from:** GitHub delivers KetChi's files. It sees your internet address and keeps it for security, as it
  does for all its pages. It doesn't see your code, messages or movies. A website is loaded anew each time, so you trust GitHub
  and us to deliver the real KetChi each time; the Android app is checked by its signature instead.
- **On the way to your partner:** browsers can't connect to a phone as directly as two phones can. Everything except calls passes
  through the free public servers of iroh. It is encrypted from end to end, so they can't read it. They see both internet
  addresses, when you are connected, and how much is sent.
- **Calls** go straight to your partner's phone, encrypted. To set one up, your browser asks a Cloudflare server
  (`stun.cloudflare.com`) for its own internet address.
- **What KetChi asks for:** the camera and microphone, only for calls. During a call, KetChi also checks how loud you two are, to
  make the movie quieter. It keeps nothing of that.

## What KetChi asks for

- **All files:** to find movies and subtitles by itself, and to delete a finished movie if you say so. You can refuse and
  pick files yourself.
- **Camera and microphone:** the camera only for calls, the microphone for calls and while you record a voice message or a secret note.
  During a call, KetChi also checks how loud you two are, to make the movie quieter. It keeps nothing of that.
- **Your screen:** only when you share it in a call. Android asks you every time.
- **Notifications:** to say that your partner is waiting. For that, KetChi asks your partner's phone about every 15 minutes
  while it is closed. No server of ours is involved.
