package app.ketchi.tv

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.util.Date
import app.ketchi.LoaderView
import app.ketchi.MovieFiles
import app.ketchi.Bars
import app.ketchi.KeptMovie
import app.ketchi.LighterCopy
import app.ketchi.SubtitleFile
import java.io.IOException
import java.io.File
import app.ketchi.copySubtitles
import app.ketchi.OUR_SUBTITLES
import androidx.media3.common.TrackSelectionOverride
import app.ketchi.Mended
import app.ketchi.MovieGap
import app.ketchi.WHOLE
import app.ketchi.blackBars
import app.ketchi.around
import app.ketchi.findGaps
import app.ketchi.PartnerMovie
import app.ketchi.Party
import app.ketchi.Status
import app.ketchi.Tick
import app.ketchi.readMovieInfo
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * The movie. While nothing covers it, OK pauses, left and right jump, and up or down brings the buttons.
 * It starts at once, and the partner can join at any moment without stopping it. From then on both stay in step, whoever
 * pauses or jumps.
 */
@OptIn(UnstableApi::class)
/** With [waits], nothing plays before someone presses play, so a partner has time to come. */
class PlayerScreen(tv: MainActivity, private var movie: Movie, private val waits: Boolean = false) : Screen(tv) {
    /** What lies over the movie. */
    /** The same as in the phone app. */
    private enum class Size(val title: Int) {
        FIT(R.string.picture_fit), FILL(R.string.picture_fill), CROP(R.string.picture_crop), STRETCH(R.string.picture_stretch)
    }

    private enum class Over { NOTHING, TIME, BUTTONS, BAR, SAYINGS, LANGUAGES, END }

    private val main = Handler(Looper.getMainLooper())
    private var stream: PartnerMovie? = null
    private val player = ExoPlayer.Builder(tv, DefaultRenderersFactory(tv).setEnableDecoderFallback(true))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setMediaSourceFactory(DefaultMediaSourceFactory(if (movie.isTheirs) MovieFiles(tv) { stream } else Mended({ BigReads(DefaultDataSource(tv, false)) }) { gaps }))
        // Cheap TVs have little memory. Usually up to 130 MB of movie would wait in it.
        .setLoadControl(
            DefaultLoadControl.Builder().setPrioritizeTimeOverSizeThresholds(false)
                .setTargetBufferBytes((if (movie.isTheirs) 48 else 24) * 1024 * 1024) // more, for when the internet is slow
                .setBufferDurationsMs(if (movie.isTheirs) 120_000 else 50_000, if (movie.isTheirs) 120_000 else 50_000, 1_500, 3_000)
                .build(),
        )
        .build()

    private val picture = PlayerView(tv).apply {
        useController = false
        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        isFocusable = false
        player = this@PlayerScreen.player
    }

    private val looks = tv.getSharedPreferences("player", Context.MODE_PRIVATE)

    /** As they left it in the last movie. */
    private var size = Size.entries.find { it.name == looks.getString(SIZE, null) }
        ?: Size.entries.getOrElse(looks.getInt(SIZE_UNTIL_0_1_9, 0)) { Size.FIT }
    private var shape = 0f // of the movie's picture: its width by its height

    /** Black bars that are part of the movie's own picture, once we have looked for them. */
    private var bars: Bars? = null

    /** Shows the picture in the chosen size, and tells the subtitles how much room is left below it. */
    private fun fitPicture() {
        val (wide, high) = view.width to view.height
        if (wide == 0 || high == 0) return
        val top = bars?.top ?: 0f
        val bottom = bars?.bottom ?: 0f
        val place = picture.layoutParams as FrameLayout.LayoutParams
        var (newWide, newHigh) = MATCH_PARENT to MATCH_PARENT
        var up = 0f
        if (size == Size.CROP && shape > 0) {
            // What is left without the bars takes the whole height. The sides are cut if there is too much of them.
            newHigh = (high / (1 - top - bottom)).roundToInt()
            newWide = (newHigh * shape).roundToInt()
            up = (bottom - top) / 2 * newHigh
        }
        picture.resizeMode = when (size) {
            Size.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            Size.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            Size.CROP -> if (shape > 0) AspectRatioFrameLayout.RESIZE_MODE_FILL else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            Size.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
        if (place.width != newWide || place.height != newHigh) {
            place.width = newWide
            place.height = newHigh
            picture.layoutParams = place
        }
        picture.translationY = up
        val shown = when {
            shape <= 0 || size == Size.STRETCH -> high.toFloat()
            size == Size.FIT -> minOf(high.toFloat(), wide / shape)
            else -> maxOf(high.toFloat(), wide / shape)
        }
        subtitles.bar = if (size == Size.CROP) 0 else maxOf(0f, (high - shown) / 2 + bottom * shown).toInt()
    }

    /** Also when the rest of KetChi is light. */
    private val look = Theme.dark(tv)

    private val playPause = look.iconButton(R.drawable.play, R.string.player_play, size = PLAY_DP, action = ::toggle).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        val space = tv.dp(20)
        setPadding(space, space, space, space)
        setBackgroundResource(R.drawable.play_back)
        imageTintList = null
        // The shape below draws the sign.
        if (Motion.on) setImageDrawable(null)
    }

    /**
     * The phone app's one shape: play, pause and loading, each melting into the next. It lies on the button, and also shows by
     * itself while the movie loads. In performance mode the button has ordinary signs, and a word says that it loads.
     */
    private val sign = if (Motion.on) LoaderView(look, null) else null
    private val loadingWord = look.words(tv.getString(R.string.player_loading), 22f).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    override val first: View = playPause
    override val coversAll = true
    private val live = tv.live
    private val isConnected = live.isPaired
    private val back = look.iconButton(R.drawable.jump_back, R.string.player_back) { jump(-STEP_MS) }
        .apply { setBackgroundResource(R.drawable.bare) }
    private val forward = look.iconButton(R.drawable.jump_forward, R.string.player_forward) { jump(STEP_MS) }
        .apply { setBackgroundResource(R.drawable.bare) }
    private val languages = LanguageList(look, tv.languages, player, object : LanguageList.Online {
        override val movie get() = this@PlayerScreen.movie.run { uri.takeUnless { isTheirs } to file }
        override fun use(file: File, name: String) = useOnline(file, name)
        override var lightsUp
            get() = subtitles.lightsUp
            set(value) {
                subtitles.lightsUp = value
                looks.edit().putBoolean(LIGHT, value).apply()
            }
    })
    private val chooseLanguages = look.iconButton(R.drawable.subtitles, R.string.player_languages) { show(Over.LANGUAGES) }
    private val changeSize = look.iconButton(R.drawable.picture_size, R.string.picture_size) {
        size = Size.entries[(size.ordinal + 1) % Size.entries.size]
        fitPicture()
        looks.edit().putString(SIZE, size.name).apply()
        tv.say(tv.getString(size.title))
        hideSoon()
    }
    private val say = look.iconButton(R.drawable.say, R.string.player_say) { show(Over.SAYINGS) }

    /** Play is in the middle of the screen's width, whatever is beside it. */
    private val buttons = FrameLayout(tv).apply {
        clipChildren = false
        addView(look.row(back, playPause, forward, gap = 18), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        // Without a phone there is nobody to talk to. Messages are used most, so they have the right side for themselves.
        if (isConnected) {
            addView(say, FrameLayout.LayoutParams(tv.dp(60), tv.dp(60), Gravity.END or Gravity.CENTER_VERTICAL))
            say.id = View.generateViewId()
            say.nextFocusRightId = say.id
        }
        addView(changeSize, FrameLayout.LayoutParams(tv.dp(60), tv.dp(60), Gravity.START or Gravity.CENTER_VERTICAL))
        changeSize.id = View.generateViewId()
        changeSize.nextFocusLeftId = changeSize.id
        // Right beside it, with a little space. It only shows if the movie has something to choose.
        addView(chooseLanguages, FrameLayout.LayoutParams(tv.dp(60), tv.dp(60), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = tv.dp(60 + 14)
        })
        chooseLanguages.visibility = View.INVISIBLE
        back.nextFocusLeftId = View.NO_ID
        forward.nextFocusRightId = View.NO_ID
    }

    private val title = look.words(movie.title, 30f).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val partner = look.words(tv.getString(R.string.partner_alone), 20f, quiet = true)
    private val bar = TimeBar(tv, knob = true).apply { layoutParams = LinearLayout.LayoutParams(0, tv.dp(22), 1f) }

    // As wide as the longest time, or the bar would change its length with every digit.
    private val at = time(Gravity.START)
    private val rest = time(Gravity.END).apply { setTextColor(look.getColor(R.color.quiet)) }

    /** When to go to bed. */
    private val ends = look.words("", 20f, quiet = true)

    private fun time(side: Int) = look.words("", 20f).apply {
        gravity = side
        fontFeatureSettings = "tnum"
        minWidth = tv.dp(if (movie.duration >= 3_600_000) 84 else 62)
    }

    private val sayings = Sayings(
        look,
        react = { reaction ->
            tv.react(reaction)
            // Out of its way, unless the movie is paused and that has to be seen.
            show(if (player.isPlaying) Over.NOTHING else Over.BUTTONS)
        },
        send = { message ->
            live.party?.pin(message)
            show(Over.BUTTONS)
        },
        speak = tv::speak,
    )

    /** Stays through everything until one of the two takes it down: up from the buttons, then OK. */
    private val pinned = look.words("", 22f).apply {
        setTextColor(look.getColorStateList(R.color.on_button))
        setBackgroundResource(R.drawable.pinned)
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.pin, 0, R.drawable.close_small, 0)
        compoundDrawableTintList = look.getColorStateList(R.color.on_button)
        compoundDrawablePadding = tv.dp(12)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = tv.dp(52)
        setPadding(tv.dp(20), 0, tv.dp(18), 0)
        visibility = View.GONE
        isClickable = true
        setOnClickListener {
            live.party?.unpin()
            playPause.requestFocus()
        }
        Motion.giveLife(this, 1.06f)
    }

    private var pinnedNow: String? = null

    private fun showPinned() {
        val message = live.party?.pinned()?.first?.ifEmpty { null }
        if (message == pinnedNow) return
        pinnedNow = message
        if (message != null) {
            pinned.text = message
            pinned.contentDescription = tv.getString(R.string.player_unpin, message)
        }
        Motion.fade(pinned, message != null)
        stayAwake()
    }

    private val timeRow = look.row(at, bar, rest, gap = 10)

    /** Title, time and buttons each have their own place and keep it. Subtitles have theirs between the last two. */
    private val over = FrameLayout(tv).apply {
        clipChildren = false
        addView(shade(R.drawable.shade_top), FrameLayout.LayoutParams(MATCH_PARENT, tv.dp(130), Gravity.TOP))
        addView(shade(R.drawable.shade), FrameLayout.LayoutParams(MATCH_PARENT, tv.dp(300), Gravity.BOTTOM))
        addView(title, FrameLayout.LayoutParams(tv.dp(620), WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = tv.dp(27)
            marginStart = tv.dp(48)
        })
        if (isConnected) addView(partner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = tv.dp(66)
            marginStart = tv.dp(48)
        })
        addView(ends, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = tv.dp(33)
            marginEnd = tv.dp(48)
        })
        addView(timeRow, place(bottom = 20, WRAP_CONTENT))
    }

    /** Play is exactly in the middle of the screen. */
    private fun middle(height: Int) = FrameLayout.LayoutParams(MATCH_PARENT, height, Gravity.CENTER).apply {
        marginStart = tv.dp(48)
        marginEnd = tv.dp(48)
    }

    /** Behind the buttons, for bright scenes. */
    private val dim = View(tv).apply {
        setBackgroundColor(0x4D000000)
        visibility = View.GONE
    }

    private fun shade(picture: Int) = View(tv).apply { setBackgroundResource(picture) }

    private fun place(bottom: Int, height: Int) = FrameLayout.LayoutParams(MATCH_PARENT, height, Gravity.BOTTOM).apply {
        bottomMargin = tv.dp(bottom)
        marginStart = tv.dp(48)
        marginEnd = tv.dp(48)
    }

    /** What is at the place they are jumping to, right above it on the time bar. */
    private val previewPicture = ImageView(tv).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val previewTime = look.words("", 22f).apply {
        gravity = Gravity.CENTER
        fontFeatureSettings = "tnum"
        setShadowLayer(tv.dp(4).toFloat(), 0f, 0f, 0xCC000000.toInt())
    }
    private val previewFrame = FrameLayout(tv).apply {
        setBackgroundResource(R.drawable.picture)
        foreground = tv.getDrawable(R.drawable.preview)
        clipToOutline = true
        visibility = View.GONE
        addView(previewPicture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    private val preview = look.column(
        previewFrame.apply { layoutParams = LinearLayout.LayoutParams(tv.dp(PREVIEW_DP), tv.dp(PREVIEW_DP * 9 / 16)) },
        previewTime.apply { layoutParams = LinearLayout.LayoutParams(tv.dp(PREVIEW_DP), WRAP_CONTENT) },
        gap = 4,
    ).apply {
        gravity = Gravity.BOTTOM
        visibility = View.GONE
    }
    private val previews = Previews(tv, movie, ::showPreview)

    /** A question or a word that stays until it's answered or the movie goes on. */
    private val note = look.words("", 24f).apply {
        setBackgroundResource(R.drawable.pinned)
        gravity = Gravity.CENTER
        maxWidth = tv.dp(800)
        setPadding(tv.dp(32), tv.dp(18), tv.dp(32), tv.dp(18))
        visibility = View.GONE
    }
    private val another = look.button(look.getString(R.string.end_another), R.drawable.film) { tv.watchAnother() }
    private val endWords = look.words("", 22f, quiet = true).apply {
        gravity = Gravity.CENTER
        maxWidth = tv.dp(760)
        maxLines = 2
    }

    /** The movie is over. Its last picture stays behind this, darkened, and nothing starts by itself. */
    private val end = look.column(
        look.words(look.getString(R.string.end_title), 56f),
        endWords,
        look.row(another, look.button(look.getString(R.string.end_again), R.drawable.play) { play(true) }).apply { setPadding(0, tv.dp(14), 0, 0) },
        gap = 14,
    ).apply {
        gravity = Gravity.CENTER
        setBackgroundColor(0xB3000000.toInt())
    }

    private val subtitles = SubtitlesView(tv).apply {
        clock = { player.currentPosition }
        lightsUp = looks.getBoolean(LIGHT, false)
    }

    /** Some files have pictures instead of words. Those can't be moved. */
    private val pictureSubtitles = SubtitleView(tv)

    override val view = FrameLayout(tv).apply {
        setBackgroundColor(Color.BLACK)
        clipChildren = false
        addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        addView(over, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(pictureSubtitles, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(subtitles, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(dim, 1, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(buttons, middle(tv.dp(PLAY_DP + 8)))
        addView(sayings, middle(tv.dp(PLAY_DP + 8)).apply { bottomMargin = tv.dp(54) }) // leaves room for the messages below
        sign?.let {
            it.controls = buttons
            addView(it, FrameLayout.LayoutParams(tv.dp(PLAY_DP), tv.dp(PLAY_DP), Gravity.CENTER))
        }
        addView(loadingWord, middle(WRAP_CONTENT))
        addView(pinned, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = tv.dp(102)
        })
        addView(languages, FrameLayout.LayoutParams(tv.dp(LIST_DP), MATCH_PARENT, Gravity.END))
        addView(preview, FrameLayout.LayoutParams(tv.dp(PREVIEW_DP), WRAP_CONTENT, Gravity.BOTTOM or Gravity.LEFT))
        addView(end, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(note, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = tv.dp(328) }) // below play, above the subtitles
        // Until the first press.
        for (view in listOf(over, buttons, sayings, languages, end)) view.visibility = View.GONE
    }

    private var shown = Over.NOTHING

    /** Where the viewer is jumping to, before the player goes there. */
    private var aim: Long? = null
    private var warned = false
    private var keptPlaceAt = 0L

    /** Whoever presses OK a moment too late means the jump that has just happened, not a pause. */
    private var landedAt = -LATE_MS
    private val hide = Runnable { show(Over.NOTHING) }
    private val land = Runnable {
        aim?.let(player::seekTo)
        landedAt = SystemClock.elapsedRealtime()
        acted()
        stopChoosing()
    }

    // ---- Damaged files ----

    /** Damaged places in the movie, once we had to look for them. The player's own thread reads this too. */
    @Volatile
    private var gaps = emptyList<MovieGap>()
    private var lookedForGaps = false

    /** From the folders around the movie. */
    private var subtitleFile: SubtitleFile? = null

    /** The viewer has just found them. They show at once, from where the movie is. */
    private fun useOnline(file: File, name: String) {
        val uri = movie.uri ?: return
        val copy = try {
            copySubtitles(tv, Uri.fromFile(file), name)
        } catch (_: IOException) {
            null // no room
        } ?: return tv.say(tv.getString(R.string.online_trouble))
        subtitleFile = copy
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        wantsOurs = true
        player.setMediaItem(item(uri), player.currentPosition)
        player.prepare()
        tv.say(tv.getString(R.string.online_here))
    }

    /** Until the new subtitles are among the movie's own, and can be chosen. */
    private var wantsOurs = false

    private fun chooseOurs(tracks: Tracks) {
        if (!wantsOurs) return
        val ours = tracks.groups.find { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).id.orEmpty().endsWith(OUR_SUBTITLES) } ?: return
        wantsOurs = false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(ours.mediaTrackGroup, 0)).build()
        if (languages.visibility == View.VISIBLE) languages.post { languages.open() } // now it can show them
    }

    private fun item(uri: Uri) =
        MediaItem.Builder().setUri(uri).setSubtitleConfigurations(listOfNotNull(subtitleFile?.forPlayer())).build()
    private var stuckSince = 0L

    /** Where the movie was a moment ago. A jump puts it there too, so only what the player skips by itself is a surprise. */
    private var placeBefore = 0L

    /** Perhaps only a part of the file is damaged. Then the movie goes on behind it. */
    private fun mend(): Boolean {
        val uri = movie.uri
        if (gone || lookedForGaps || movie.isTheirs || uri == null) return false
        lookedForGaps = true
        val position = player.currentPosition
        tell(tv.getString(R.string.gap_looking))
        thread {
            val found = findGaps(tv, uri)
            main.post {
                if (gone) return@post
                Motion.fade(note, false)
                if (found.isEmpty()) return@post giveUp()
                gaps = found
                if (Log.isLoggable(TAG, Log.DEBUG)) for (gap in found) Log.d(TAG, "gap ${gap.from} to ${gap.to}, bytes from ${gap.at}")
                player.setMediaItem(item(uri), position)
                player.prepare()
            }
        }
        return true
    }

    private fun giveUp() {
        val begun = keptPlaceAt > 0 || lookedForGaps && player.currentPosition > 5_000
        if (tv.isOnTop(this)) tv.back()
        thread {
            val why = when {
                tv.movies.partHere(movie) >= WHOLE -> R.string.player_cannot
                begun -> R.string.gap_end
                else -> R.string.player_holes
            }
            tv.runOnUiThread { tv.say(tv.getString(why), 8_000) }
        }
    }

    /** Where nothing can be read, the movie goes on behind it, for both. */
    private fun stepOverGap() {
        val now = SystemClock.elapsedRealtime()
        val before = placeBefore
        placeBefore = player.currentPosition
        // Over a short hole the player gets by itself, together with the sound.
        val crossed = placeBefore - before > 1_500 && player.playWhenReady && gaps.any { gap ->
            val to = gap.to ?: return@any false
            before in gap.from - 1_500 until to && placeBefore in to - 500..to + 3_000
        }
        if (crossed) {
            saySkipped(placeBefore - before)
            return acted()
        }
        // Where the file ends too early, the player would go on counting without a picture until the movie should be over.
        if (player.playWhenReady && aim == null && gaps.any { it.from >= 0 && it.to == null && placeBefore > it.from + 1_000 }) {
            play(false)
            return tv.say(tv.getString(R.string.gap_end), 8_000)
        }
        val stuck = gaps.isNotEmpty() && aim == null && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        if (!stuck) stuckSince = now
        if (now - stuckSince < 1_500) return
        val at = player.currentPosition
        // Around a gap, sound and picture may stop at different places. Then the player waits for one of them, just before it.
        val gap = gaps.around(at) ?: if (now - stuckSince < 5_000) return else gaps.firstOrNull { it.from >= at }
        stuckSince = now
        val to = if (gap == null) at + STEP_MS else gap.to
        if (to == null) {
            play(false)
            return tv.say(tv.getString(R.string.gap_end), 8_000)
        }
        saySkipped(to - player.currentPosition)
        player.seekTo(to)
        acted()
    }

    private fun saySkipped(time: Long) {
        val seconds = maxOf(1, (time + 500) / 1_000)
        val length = if (seconds < 60) tv.getString(R.string.seconds, seconds) else tv.getString(R.string.minutes_seconds, seconds / 60, seconds % 60)
        tv.say(tv.getString(R.string.gap_skipped, length))
    }

    /** They have arrived, or changed their mind. */
    private fun stopChoosing() {
        aim = null
        bar.held = shown == Over.BAR
        previews.rest()
        preview.visibility = View.GONE
        previewFrame.visibility = View.GONE
        subtitles.visibility = View.VISIBLE
        pictureSubtitles.visibility = View.VISIBLE
        showTime()
    }

    private fun showPreview(picture: Bitmap) {
        previewPicture.setImageBitmap(picture)
        previewFrame.visibility = View.VISIBLE
    }

    /** Right above the knob, with its middle over it, as far as the screen allows. The buttons would be in its way, and ten seconds need no picture. */
    private fun choosePlace(at: Long, whole: Long) {
        if (shown == Over.BUTTONS) return
        previewTime.text = clock(at)
        previews.want(at)?.let(::showPreview)
        subtitles.visibility = View.INVISIBLE // they belong to another place
        pictureSubtitles.visibility = View.INVISIBLE
        val room = (bar.parent as View).left + bar.left
        val knob = bar.height / 2f
        val middle = room + knob + (bar.width - 2 * knob) * at / whole
        val half = tv.dp(PREVIEW_DP) / 2f
        preview.translationX = (middle - half).coerceIn(tv.dp(16).toFloat(), view.width - tv.dp(16) - 2 * half)
        preview.translationY = -tv.dp(50).toFloat()
        preview.visibility = View.VISIBLE
    }
    private val follow = object : Runnable {
        override fun run() {
            showTime()
            lookAfterViewer()
            stepOverGap()
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying && now - keptPlaceAt > KEEP_PLACE_MS) {
                keptPlaceAt = now
                remember() // in case the power goes
            }
            main.postDelayed(this, 500)
        }
    }

    override fun onShown() {
        live.isWatching = true
        if (movie.isTheirs) {
            partner.setText(R.string.partner_asked)
            player.playWhenReady = !waits
        } else {
            val uri = movie.uri ?: return
            if (waits) play(false) else player.play()
            thread {
                val found = tv.movies.subtitles(uri)
                main.post {
                    if (gone) return@post
                    subtitleFile = found
                    player.setMediaItem(item(uri), tv.places.of(movie))
                    player.prepare()
                }
                val info = readMovieInfo(tv, uri, movie.file)
                main.post { if (!gone) live.movie = info }
                val part = tv.movies.partHere(movie)
                val black = blackBars(tv, uri)
                main.post {
                    if (gone || black == null) return@post
                    bars = black
                    fitPicture()
                }
                if (part < WHOLE) main.post { if (!gone) tv.say(tv.getString(R.string.player_part, (part * 100).toInt())) }
            }
        }
        follow.run()
        playPause.requestFocus()
        showPinned()
    }

    // ---- In step with the phone ----

    private var gone = false
    private var asked = false
    private var offered = false
    private var follows = false
    private var askedAt = 0L
    private var settledAt = 0L
    private var theirName: String? = null

    /** They went on with a movie from the first screen, and the partner hasn't been met yet. */
    private var hopsBack = waits
    private var told = false
    private var together = false

    fun position() = aim ?: player.currentPosition
    fun isLoading() = player.playbackState == Player.STATE_BUFFERING && !gone

    fun describe(json: JSONObject) {
        json.put("movie", movie.title).put("duration", player.duration.coerceAtLeast(0)).put("position", position())
            .put("playing", player.playWhenReady && player.playbackState != Player.STATE_ENDED).put("loading", isLoading())
            .put("hopsBack", waits).put("together", together)
    }

    /** The visit to the room that all of this belongs to. After Home and back it's another one, which knows nothing yet. */
    private var visit: Party? = null

    private fun beginVisit(party: Party) {
        visit = party
        dropLighter()
        told = false
        together = false
        asked = false
        offered = false
        follows = false
        askedAt = 0
        if (stream == null) return
        player.stop()
        stream?.close()
        stream = null
    }

    fun follow(tick: Tick) {
        val party = live.party ?: return
        if (gone) return
        if (party !== visit) beginVisit(party)
        if (movie.isTheirs && stream == null) return stream(party, tick)
        if (!told && tick.status != Status.CONNECTING && player.playbackState == Player.STATE_READY && player.duration > 0) {
            told = true
            // Whoever finds the other one already in the movie follows. Otherwise both would send their place, and the one who
            // has been watching might be pulled to where the other one just opened it.
            // Our own phone is no viewer: its room still knows the last movie, which may have been paused.
            follows = !live.followsPhone && (tick.status == Status.TOGETHER || tick.status == Status.DIFFERENT_LENGTHS)
            party.opened(player.duration, player.currentPosition)
        }
        showPinned()
        showAsking(party.partnerAsks())
        if (tick.status != Status.TOGETHER || !told) {
            if (together) {
                showPartner(R.string.partner_alone, here = false)
                if (!live.followsPhone) tv.say(tv.getString(R.string.partner_gone))
            }
            // Watching alone is fine. Only a movie that doesn't fit is worth a word.
            if (!together && tick.status == Status.DIFFERENT_LENGTHS) showPartner(R.string.partner_different, here = false)
            if (!together && tick.status == Status.PARTNER_OPENING && !live.followsPhone) showPartner(R.string.partner_opening, here = false)
            together = false
            if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f) // nobody to catch up with
            return
        }
        if (!together) {
            if (hopsBack && follows && tick.playing == null) return // where the partner is comes a moment later
            val justBegun = tick.playing != true && (tick.seek ?: position()) < BEGINNING_MS
            val brings = hopsBack && follows && justBegun && position() > BEGINNING_MS
            hopsBack = false
            if (brings) follows = false
            // They join where the movie is by now, and nothing stops for it.
            together = true
            if (brings || !movie.isTheirs && !follows) party.viewerActed(player.playWhenReady, position())
            // The place of the one we follow takes a moment to arrive. Until then the room only knows an old one.
            settledAt = if (follows) SystemClock.elapsedRealtime() + SETTLE_MS else 0
            follows = false // whoever comes later finds us here
            if (!live.followsPhone) {
                showPartner(R.string.partner_joined, here = true)
                tv.say(tv.getString(R.string.partner_joined))
            }
            return
        }
        if (aim != null) return // the viewer is just choosing another place
        if (tick.playing != true && SystemClock.elapsedRealtime() < settledAt) return
        if (tick.playing != null && tick.playing != player.playWhenReady) {
            player.playWhenReady = tick.playing
            if (tick.playing) show(Over.TIME) else show(Over.BUTTONS)
        }
        if (tick.seek != null) player.seekTo(tick.seek)
        if (tick.speed != player.playbackParameters.speed) player.setPlaybackSpeed(tick.speed)
    }

    /** Their phone has to say yes first, and then the movie comes while it plays. */
    private fun stream(party: Party, tick: Tick) {
        if (!asked) {
            asked = true
            party.askForMovie()
        }
        if (tick.status == Status.WAITING_FOR_PARTNER) return showPartner(R.string.partner_not_there, here = false)
        val now = SystemClock.elapsedRealtime()
        if (askedAt == 0L) {
            askedAt = now
            sign?.show(LoaderView.Shape.LOADING)
        }
        val size = party.offeredSize()
        if (size == null) {
            // It's a black screen until then, so it has to say something.
            if (now - askedAt > NO_ANSWER_MS && note.visibility != View.VISIBLE) tell(tv.getString(R.string.partner_no_movie))
            return showPartner(R.string.partner_asked, here = false)
        }
        Motion.fade(note, false)
        // The whole movie also comes to this TV while they watch, if there's room.
        val kept = live.theirs?.let { KeptMovie.open(tv, it, size) }
        live.theirs?.let {
            theirName = it.name
            movie = Movie.theirs(tv, it.name)
            title.text = movie.title
        }
        stream = PartnerMovie(party, size, kept) { tv.runOnUiThread { if (!gone) tv.say(tv.getString(R.string.movie_kept)) } }
        player.setMediaItem(MediaItem.fromUri(movie.uri ?: return), tv.places.of(movie))
        player.prepare()
    }

    private var partnerWords = 0

    private fun showPartner(words: Int, here: Boolean) {
        if (words == partnerWords) return
        partnerWords = words
        Motion.turnInto(partner) {
            partner.setText(words)
            partner.setTextColor(look.getColor(if (here) R.color.white else R.color.quiet))
        }
    }

    /** Their phone doesn't have this movie, so it gets it from here. They are paired, which is enough of a yes. */
    private fun showAsking(asks: Boolean) {
        if (!asks || offered || movie.isTheirs) return
        offered = live.offer(movie)
        if (offered) tv.say(tv.getString(R.string.partner_sent))
    }

    private var lighter: LighterCopy? = null

    /** Their internet is slow, so this TV makes a smaller copy while both watch, as a phone would. See [LighterCopy]. */
    fun makeLighter() {
        val uri = movie.uri ?: return
        val party = live.party
        if (gone || lighter != null || movie.isTheirs || player.duration <= 0) return
        // It takes a second decoder and an encoder. With 2 GB, Android closed other apps and then KetChi, within two minutes.
        val memory = ActivityManager.MemoryInfo().also(tv.getSystemService(ActivityManager::class.java)::getMemoryInfo)
        if (memory.totalMem < LIGHTER_MEMORY) {
            live.send("lighter") { put("parts", 0).put("cannot", true) }
            return
        }
        val copy = LighterCopy(tv.applicationContext, uri, player.duration) {
            tv.runOnUiThread {
                dropLighter()
                if (gone || live.party !== party) return@runOnUiThread
                // This TV can't make one of this movie. They get the original again.
                live.offer(movie)
                live.send("lighter") { put("parts", 0) }
            }
        }
        lighter = copy
        party?.offerLighter(copy.folder.path, copy.count)
        live.send("lighter") { put("parts", copy.count) }
        tv.say(tv.getString(R.string.lighter_making))
    }

    private fun dropLighter() {
        lighter?.close()
        lighter = null
    }

    private fun acted() {
        if (together) live.party?.viewerActed(player.playWhenReady, position())
        if (live.isSecondScreen) tv.tell()
    }

    /** What the phone knows about the partner. */
    private var partnerIsHere = false

    fun showTogether(on: Boolean) {
        if (on && !partnerIsHere) tv.say(tv.getString(R.string.partner_joined))
        partnerIsHere = on
        showPartner(if (on) R.string.partner_joined else R.string.partner_alone, here = on)
    }

    /** From the phone, where they have already chosen the place. */
    fun seek(to: Long) {
        jump(to - position())
        main.removeCallbacks(land)
        if (aim != null) land.run()
    }

    override fun onLeft() {
        play(false) // with the buttons, so it's clear why nothing moves when they return
        remember()
    }

    override fun onClosed() {
        tv.chat.open(false)
        tv.chat.place(CHAT_DP, ChatView.ROOM_DP)
        remember()
        gone = true
        main.removeCallbacksAndMessages(null)
        previews.close()
        dropLighter()
        player.release()
        stream?.close()
        live.isWatching = false
        live.movie = null
        live.leaveMovie()
    }

    private fun remember() {
        if (player.playbackState == Player.STATE_IDLE || player.duration <= 0) return // it never opened
        if (movie.isTheirs && theirName == null) return // nobody could find it again
        tv.places.keep(movie, if (player.playbackState == Player.STATE_ENDED) player.duration else position(), player.duration)
    }

    override fun onBack(): Boolean {
        if (aim != null) {
            main.removeCallbacks(land)
            stopChoosing()
            return true
        }
        when (shown) {
            Over.SAYINGS, Over.LANGUAGES -> show(Over.BUTTONS)
            Over.BAR -> show(if (player.isPlaying) Over.NOTHING else Over.BUTTONS)
            Over.BUTTONS, Over.TIME -> if (player.isPlaying) show(Over.NOTHING) else return false
            Over.NOTHING, Over.END -> return false
        }
        return true
    }

    // ---- Are you still watching? ----

    private val still = if (Log.isLoggable("KetChiSleep", Log.DEBUG)) StillThere(20_000, 10_000) else StillThere() // short, for testing
    private var answering = false

    /** The viewer did something. Returns whether that only answered the question. */
    fun sign(): Boolean {
        val answered = still.sign(SystemClock.elapsedRealtime())
        if (answered) Motion.fade(note, false)
        return answered
    }

    private fun lookAfterViewer() {
        val left = if (Log.isLoggable("KetChiSleep", Log.DEBUG)) Long.MAX_VALUE else player.duration - position()
        when (still.check(SystemClock.elapsedRealtime(), player.isPlaying, left)) {
            StillThere.Step.NOTHING -> {}
            StillThere.Step.ASK -> tell(tv.getString(R.string.still_ask))
            StillThere.Step.PAUSE -> {
                val at = position()
                play(false) // for both, like any other pause
                live.send("asleep") { put("at", at) }
                tell(tv.getString(R.string.still_paused, clock(at)))
            }
        }
    }

    /** The pause itself comes on its own way. */
    fun partnerAsleep(at: Long) {
        tell(tv.getString(R.string.still_partner, clock(at)))
        // It should be here in a moment. If it never comes, the words would be wrong.
        main.removeCallbacks(notAsleep)
        main.postDelayed(notAsleep, 10_000)
    }

    private val notAsleep = Runnable { if (player.playWhenReady && !still.isAsking) Motion.fade(note, false) }

    private fun tell(words: String) {
        note.text = words
        Motion.fade(note, true)
    }

    private fun sayGoodbye() {
        // The file ends here, the movie doesn't.
        if (gaps.around(player.currentPosition)?.let { it.to == null } == true) {
            play(false)
            return tv.say(tv.getString(R.string.gap_end), 8_000)
        }
        endWords.text = tv.getString(if (if (live.followsPhone) partnerIsHere else together) R.string.end_together else R.string.end_alone, movie.title)
        show(Over.END)
        tv.celebrate()
    }

    override fun onKey(event: KeyEvent): Boolean {
        // The press that answers does nothing else, and neither does letting go of that button.
        if (event.action == KeyEvent.ACTION_DOWN) answering = sign() || answering && event.repeatCount > 0
        if (answering) {
            if (event.action == KeyEvent.ACTION_UP) answering = false
            return true
        }
        val pressed = event.action == KeyEvent.ACTION_DOWN
        val once = pressed && event.repeatCount == 0
        val free = shown == Over.NOTHING || shown == Over.TIME || shown == Over.BAR
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (once) toggle()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (once) play(true)
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> if (once) play(false)
            KeyEvent.KEYCODE_MEDIA_REWIND -> if (pressed) jump(-stepFor(event))
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (pressed) jump(stepFor(event))
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!free) return stay()
                if (pressed) jump(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -stepFor(event) else stepFor(event))
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!free) return stay()
                if (once && aim != null) {
                    main.removeCallbacks(land)
                    land.run()
                } else if (once && SystemClock.elapsedRealtime() - landedAt > LATE_MS) {
                    toggle()
                    if (shown != Over.BAR) show(Over.BUTTONS)
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!free) return stay()
                if (once) {
                    if (aim != null) {
                        main.removeCallbacks(land)
                        stopChoosing()
                    }
                    show(Over.BUTTONS)
                }
            }
            // Down to the time bar, from the buttons as well as from the movie.
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!free && (shown != Over.BUTTONS || pinned.isFocused)) return stay()
                if (once && shown != Over.BAR) show(Over.BAR)
            }
            else -> return false
        }
        return true
    }

    /** The buttons get this one, and stay a little longer. */
    private fun stay(): Boolean {
        hideSoon()
        return false
    }

    /** Holding the button goes faster and faster. */
    private fun stepFor(event: KeyEvent) = when {
        // On the bar they are looking for a scene, and in a long movie ten seconds are nothing.
        event.repeatCount < 8 -> if (shown == Over.BAR && player.duration > LONG_MS) 3 * STEP_MS else STEP_MS
        event.repeatCount < 24 -> 3 * STEP_MS
        else -> 6 * STEP_MS
    }

    private fun toggle() = play(Util.shouldShowPlayButton(player))

    fun play(on: Boolean) {
        if (on && player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = on
        acted()
        when {
            shown != Over.NOTHING && shown != Over.TIME -> hideSoon()
            on -> show(Over.TIME)
            else -> show(Over.BUTTONS) // these stay, so nobody wonders why it stopped
        }
    }

    fun jump(by: Long) {
        val end = player.duration.takeIf { it > 0 } ?: return
        aim = ((aim ?: player.currentPosition) + by).coerceIn(0, end)
        bar.held = true
        Motion.swing(if (by < 0) back else forward, if (by < 0) 40f else -40f)
        if (shown == Over.NOTHING) show(Over.TIME) else hideSoon()
        choosePlace(aim ?: return, end)
        // Jump once, when they have arrived, rather than for every press. OK is quicker, and Back stays where the movie is.
        main.removeCallbacks(land)
        main.postDelayed(land, if (shown == Over.BAR) 3_000 else 1_200) // time to look at the picture
        showTime()
    }

    private fun show(what: Over) {
        shown = what
        // First show and choose the new ones, then hide the old: hiding the chosen button would send the remote anywhere.
        Motion.fade(over, what != Over.NOTHING && what != Over.END)
        // Beside the list: the subtitles, so the choice can be seen at once. What has no room there steps aside.
        val listed = what == Over.LANGUAGES
        subtitles.isLifted = what != Over.NOTHING && what != Over.END && !listed
        for (view in listOf(ends, timeRow)) view.visibility = if (listed) View.INVISIBLE else View.VISIBLE
        Motion.fade(dim, what == Over.BUTTONS || what == Over.SAYINGS)
        if (what == Over.END) {
            Motion.fade(end, true)
            another.requestFocus()
        }
        if (what == Over.BUTTONS) {
            Motion.fade(buttons, true)
            playPause.requestFocus()
        }
        if (what == Over.SAYINGS) {
            Motion.fade(sayings, true)
            sayings.choose()
            sayings.pop()
        }
        if (what == Over.LANGUAGES) {
            Motion.fade(languages, true)
            languages.open()
        }
        pinned.isFocusable = what == Over.BUTTONS
        bar.held = what == Over.BAR || aim != null
        if (what != Over.BUTTONS) Motion.fade(buttons, false)
        if (what != Over.SAYINGS) Motion.fade(sayings, false)
        if (what != Over.LANGUAGES) Motion.fade(languages, false)
        when (what) {
            Over.SAYINGS -> tv.chat.place(CHAT_DP, 184)
            Over.BUTTONS -> tv.chat.place(CHAT_DP, 130) // below the button for messages
            Over.BAR -> tv.chat.place(232, 150) // above the small picture
            else -> tv.chat.place(CHAT_DP, ChatView.ROOM_DP)
        }
        tv.chat.open(what == Over.SAYINGS)
        makeWay()
        if (what != Over.END) Motion.fade(end, false)
        showPlaying()
        showTime()
        hideSoon()
    }

    /** Raised above the time bar, the subtitles would meet the list or the messages. So they go beside them. */
    fun makeWay() {
        val room = when (shown) {
            Over.LANGUAGES -> tv.dp(LIST_DP)
            Over.SAYINGS, Over.BUTTONS -> tv.chat.across
            else -> 0
        }
        for (view in listOf(subtitles, pictureSubtitles)) {
            val place = view.layoutParams as FrameLayout.LayoutParams
            if (place.marginEnd == room) continue
            place.marginEnd = room
            view.layoutParams = place
        }
    }

    private fun hideSoon() {
        main.removeCallbacks(hide)
        if (movie.isTheirs && stream == null && !gone) return // nothing to see yet but these
        val mayGo = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        if (shown == Over.TIME || (shown == Over.BUTTONS || shown == Over.BAR) && mayGo) {
            main.postDelayed(hide, if (shown == Over.BAR) 6_000 else 4_000)
        }
    }

    /** A pinned message has to be seen while the movie is paused. After half an hour the TV may rest, to spare its screen. */
    private fun stayAwake() {
        main.removeCallbacks(mayRest)
        picture.keepScreenOn = player.isPlaying || pinnedNow != null
        if (!player.isPlaying && pinnedNow != null) main.postDelayed(mayRest, 30 * 60_000L)
    }

    private val mayRest: Runnable = Runnable { picture.keepScreenOn = false }

    private var showsPlay: Boolean? = null

    private fun showPlaying() {
        val canPlay = Util.shouldShowPlayButton(player)
        main.removeCallbacks(sayLoading)
        if (player.playbackState == Player.STATE_BUFFERING) {
            main.postDelayed(sayLoading, 350) // too short to notice otherwise
        } else {
            sign?.show(if (canPlay) LoaderView.Shape.PLAY else LoaderView.Shape.PAUSE)
            loadingWord.visibility = View.GONE
        }
        if (canPlay == showsPlay) return
        showsPlay = canPlay
        if (sign == null) playPause.setImageResource(if (canPlay) R.drawable.play else R.drawable.pause)
        playPause.contentDescription = tv.getString(if (canPlay) R.string.player_play else R.string.player_pause)
    }

    private val sayLoading = Runnable {
        if (aim != null) return@Runnable // the picture on the time bar is there
        sign?.show(LoaderView.Shape.LOADING)
        loadingWord.visibility = if (sign == null && (shown == Over.NOTHING || shown == Over.TIME)) View.VISIBLE else View.GONE
    }

    private val clockTime = DateFormat.getTimeFormat(tv)

    private fun showTime() {
        if (shown == Over.NOTHING) return
        val whole = if (player.duration > 0) player.duration else movie.duration // until the file is open
        val now = aim ?: player.currentPosition
        at.text = clock(now)
        rest.text = "−" + clock(maxOf(0, whole - now))
        val end = if (whole == 0L) "" else tv.getString(R.string.player_ends, clockTime.format(Date(System.currentTimeMillis() + whole - now)))
        if (ends.text.toString() != end) ends.text = end
        bar.ready = if (whole == 0L) 0f else player.bufferedPosition.toFloat() / whole
        bar.part = if (whole == 0L) 0f else now.toFloat() / whole
    }

    private fun clock(time: Long): String {
        val seconds = time / 1000
        val (hours, minutes) = seconds / 3600 to seconds / 60 % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds % 60) else "%d:%02d".format(minutes, seconds % 60)
    }

    // Last, as it already shows the buttons and needs everything above.
    init {
        view.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) view.post(::fitPicture)
        }
        picture.subtitleView?.visibility = View.GONE
        tv.languages.applyTo(player)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height == 0) return
                shape = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                fitPicture()
            }

            override fun onCues(cueGroup: CueGroup) {
                val (pictures, words) = cueGroup.cues.partition { it.bitmap != null }
                subtitles.show(words)
                pictureSubtitles.setCues(pictures)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                stayAwake()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                showPlaying()
                hideSoon()
                // Another app took the sound, or the headphones are out: a pause like any other, for both.
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) acted()
                if (playWhenReady && !still.isAsking) Motion.fade(note, false)
            }

            override fun onPositionDiscontinuity(from: Player.PositionInfo, to: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) placeBefore = to.positionMs
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) sayGoodbye() else if (shown == Over.END) show(Over.TIME) // one of them started it again
                showPlaying()
            }

            override fun onPlayerError(error: PlaybackException) {
                // Later, as this may come while the screen is still opening.
                main.post { if (!mend()) giveUp() }
            }

            override fun onTracksChanged(tracks: Tracks) {
                chooseOurs(tracks)
                chooseLanguages.visibility = if (languages.hasChoice()) View.VISIBLE else View.INVISIBLE
                // A movie without sound is fine. Sound that this TV doesn't know isn't.
                val silent = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO, true)
                val missing = !tracks.isEmpty && (silent || !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true))
                if (missing && !warned) tv.say(tv.getString(R.string.player_partly))
                warned = warned || missing
            }
        })
        // For testing: adb shell setprop log.tag.KetChiTV DEBUG
        if (Log.isLoggable(TAG, Log.DEBUG)) player.addAnalyticsListener(EventLogger(TAG))
        show(Over.BUTTONS)
    }

    private companion object {
        const val TAG = "KetChiTV"

        /** By name, so a new size in the list never changes what somebody chose. */
        const val SIZE = "picture"
        const val LIGHT = "wordsLight"
        const val LIGHTER_MEMORY = 3_500_000_000L
        const val SIZE_UNTIL_0_1_9 = "pictureSize"
        const val PLAY_DP = 88 // as on the phone
        const val STEP_MS = 10_000L
        const val LONG_MS = 40 * 60_000L
        const val LATE_MS = 1_500L
        const val PREVIEW_DP = 240
        const val LIST_DP = 380
        const val CHAT_DP = 104 // above the time bar
        const val NO_ANSWER_MS = 12_000L
        const val SETTLE_MS = 1_000L
        const val BEGINNING_MS = 10_000L
        const val KEEP_PLACE_MS = 20_000L
    }
}
