package app.ketchi

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.SurfaceView
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.io.IOException
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import kotlin.math.roundToInt

/**
 * Plays with VLC what Android itself can't: unusual or damaged files, and sound formats such as
 * DTS. It behaves like any other Media3 player, so the controls and the syncing stay the same.
 */
@UnstableApi
class VlcPlayer(
    private val context: Context,
    look: SubtitleLook,
    size: SubtitleSize,
    /** Where to get a movie that isn't a file on this phone. */
    private val addressOf: (Uri) -> Uri?,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val vlc = LibVLC(context, arrayListOf("--no-video-title-show") + looks(look, size))
    private val vlcPlayer = MediaPlayer(vlc)
    private var item: MediaItem? = null
    private var file: ParcelFileDescriptor? = null
    private var media: IMedia? = null

    private var state = Player.STATE_IDLE
    private var error: PlaybackException? = null
    private var playWhenReady = false
    private var speed = 1f
    private var duration = C.TIME_UNSET

    /** VLC reports the time only a few times a second, so remember when it did. */
    private var position = 0L

    /**
     * VLC opens its picture only once it plays. So it first plays without sound until there is a
     * picture, and only then goes to the right place, paused or not.
     */
    private var warmingUp = false
    private var warmUpFrom = 0L

    /**
     * After a jump, VLC draws nothing new while it is paused. So it plays silently until it has
     * reached the new place. This counts down how often it may still report another time.
     */
    private var redrawing = 0
    private var drawnBefore = -1

    private var firstFrame = false
    private var shape = VideoSize.UNKNOWN
    private var screen: SurfaceView? = null
    private val screenResized = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        fitScreen(view)
    }

    init {
        vlcPlayer.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.TimeChanged ->
                    if (redrawing > 0) {
                        redrawing--
                        // It reports the new time before it has drawn the picture, so count those too.
                        val drawn = media?.stats?.displayedPictures ?: 0
                        if (drawnBefore < 0 && event.timeChanged - position in 0..CLOSE_MS) drawnBefore = drawn
                        val there = drawnBefore >= 0 && drawn > drawnBefore
                        if (there || redrawing == 0) finishRedraw()
                    } else if (!warmingUp) {
                        // Time moves on again, so whatever it was loading has come.
                        if (state == Player.STATE_BUFFERING && event.timeChanged > position && duration > 0) {
                            state = Player.STATE_READY
                        }
                        position = event.timeChanged
                    } else if (event.timeChanged > warmUpFrom + LONGEST_WARM_UP_MS) {
                        finishWarmUp() // there may be no picture at all
                    }
                MediaPlayer.Event.LengthChanged -> if (event.lengthChanged > 0) duration = event.lengthChanged
                MediaPlayer.Event.Playing, MediaPlayer.Event.Paused ->
                    if (warmingUp || redrawing > 0) vlcPlayer.volume = 0 else if (duration > 0) state = Player.STATE_READY
                MediaPlayer.Event.Buffering ->
                    if (!warmingUp && redrawing == 0 && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)) {
                        state = if (event.buffering < 100f || duration <= 0) Player.STATE_BUFFERING else Player.STATE_READY
                    }
                MediaPlayer.Event.EndReached -> {
                    warmingUp = false
                    redrawing = 0
                    vlcPlayer.volume = 100
                    state = Player.STATE_ENDED
                    position = duration
                }
                MediaPlayer.Event.EncounteredError -> fail(null)
                // Until it hears this, the player view keeps the picture covered.
                MediaPlayer.Event.Vout -> {
                    firstFrame = event.voutCount > 0
                    vlcPlayer.currentVideoTrack?.let { if (it.width > 0 && it.height > 0) shape = shapeOf(it) }
                    if (firstFrame && warmingUp) finishWarmUp()
                }
                else -> return@setEventListener
            }
            invalidateState()
            firstFrame = false
        }
    }

    override fun getState(): State {
        val moving = playWhenReady && state == Player.STATE_READY
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlaybackState(state)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setPlayerError(error)
            .setNewlyRenderedFirstFrame(firstFrame)
            .setVideoSize(shape)
            .setSeekBackIncrementMs(5_000)
            .setSeekForwardIncrementMs(15_000)
            .setContentPositionMs(
                if (moving) PositionSupplier.getExtrapolating(position, speed) else PositionSupplier.getConstant(position),
            )
        item?.let {
            val movie = MediaItemData.Builder("movie")
                .setMediaItem(it)
                .setDurationUs(if (duration > 0) duration * 1000 else C.TIME_UNSET)
                .setIsSeekable(true)
            builder.setPlaylist(listOf(movie.build()))
        }
        return builder.build()
    }

    override fun handleSetMediaItems(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        close()
        item = items.firstOrNull()
        position = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        duration = C.TIME_UNSET
        shape = VideoSize.UNKNOWN
        state = Player.STATE_IDLE
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val uri = item?.localConfiguration?.uri ?: return done()
        error = null
        state = Player.STATE_BUFFERING
        try {
            openAndStart(uri)
        } catch (e: IOException) {
            fail(e)
        } catch (e: SecurityException) {
            fail(e)
        }
        return done()
    }

    private fun openAndStart(uri: Uri) {
        file?.close()
        file = null
        val address = addressOf(uri)
        if (address != null) return start(Media(vlc, address))
        val opened = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("no such file")
        file = opened
        start(Media(vlc, opened.fileDescriptor))
    }

    private fun start(movie: IMedia) {
        movie.setHWDecoderEnabled(true, false)
        movie.addOption(":start-time=${position / 1000.0}")
        vlcPlayer.media = movie
        media?.release()
        media = movie
        warmingUp = true
        warmUpFrom = position
        vlcPlayer.volume = 0
        vlcPlayer.play()
        vlcPlayer.rate = speed
        item?.localConfiguration?.subtitleConfigurations?.forEach { addSubtitles(it) }
    }

    private fun finishWarmUp() {
        warmingUp = false
        if (duration > 0) state = Player.STATE_READY
        if (playWhenReady) {
            vlcPlayer.setTime(position, false)
            vlcPlayer.volume = 100
        } else {
            redraw()
        }
    }

    private fun redraw() {
        redrawing = MOST_REPORTS
        state = Player.STATE_BUFFERING
        drawnBefore = -1
        vlcPlayer.volume = 0
        vlcPlayer.setTime(position, false)
        vlcPlayer.play()
    }

    private fun finishRedraw() {
        redrawing = 0
        if (duration > 0) state = Player.STATE_READY
        if (!playWhenReady) vlcPlayer.pause()
        vlcPlayer.volume = 100
    }

    /** VLC wants an ordinary file. */
    private fun addSubtitles(subtitles: MediaItem.SubtitleConfiguration) {
        val extension = when (subtitles.mimeType) {
            androidx.media3.common.MimeTypes.TEXT_VTT -> "vtt"
            androidx.media3.common.MimeTypes.TEXT_SSA -> "ass"
            else -> "srt"
        }
        val copy = File(context.cacheDir, "vlc.$extension")
        try {
            context.contentResolver.openInputStream(subtitles.uri)?.use { from -> copy.outputStream().use(from::copyTo) }
            vlcPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(copy), true)
        } catch (_: IOException) {
            // The movie simply goes on without them.
        } catch (_: SecurityException) {
        }
    }

    private fun fail(cause: Throwable?) {
        state = Player.STATE_IDLE
        error = PlaybackException("VLC can't play this file", cause, PlaybackException.ERROR_CODE_UNSPECIFIED)
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        position = currentPosition // before the clock starts or stops
        this.playWhenReady = playWhenReady
        if (!warmingUp && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)) {
            if (playWhenReady) {
                redrawing = 0
                vlcPlayer.volume = 100
                vlcPlayer.play()
            } else if (state == Player.STATE_BUFFERING) {
                redraw() // paused, VLC would never say that it can go on
            } else if (redrawing == 0) {
                vlcPlayer.pause()
            }
        }
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        position = if (positionMs == C.TIME_UNSET) 0 else positionMs
        val uri = item?.localConfiguration?.uri
        if (state == Player.STATE_ENDED && uri != null) {
            // VLC has finished with the file, so begin again from there.
            state = Player.STATE_BUFFERING
            vlcPlayer.stop()
            try {
                openAndStart(uri)
            } catch (e: IOException) {
                fail(e)
            } catch (e: SecurityException) {
                fail(e)
            }
        } else if (!warmingUp) {
            if (playWhenReady) vlcPlayer.setTime(position, false) else redraw()
        }
        return done()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        position = currentPosition
        speed = playbackParameters.speed
        vlcPlayer.rate = speed
        return done()
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        removeScreen()
        val view = videoOutput as? SurfaceView ?: return done()
        screen = view
        vlcPlayer.vlcVout.setVideoView(view)
        fitScreen(view)
        view.addOnLayoutChangeListener(screenResized)
        vlcPlayer.vlcVout.attachViews()
        return done()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        if (videoOutput == null || videoOutput === screen) removeScreen()
        return done()
    }

    /** The player view already gives the screen the shape the viewer wants, so VLC just covers it. */
    private fun fitScreen(view: View) {
        if (view.width == 0 || view.height == 0) return
        vlcPlayer.vlcVout.setWindowSize(view.width, view.height)
        vlcPlayer.aspectRatio = "${view.width}:${view.height}"
        vlcPlayer.scale = 0f
    }

    private fun shapeOf(track: IMedia.VideoTrack): VideoSize {
        val dots = if (track.sarNum > 0 && track.sarDen > 0) track.sarNum.toFloat() / track.sarDen else 1f
        val onItsSide = track.orientation >= IMedia.VideoTrack.Orientation.LeftTop
        return if (onItsSide) VideoSize(track.height, track.width, 1 / dots) else VideoSize(track.width, track.height, dots)
    }

    private fun removeScreen() {
        val view = screen ?: return
        screen = null
        view.removeOnLayoutChangeListener(screenResized)
        vlcPlayer.vlcVout.detachViews()
    }

    override fun handleStop(): ListenableFuture<*> {
        position = currentPosition
        close()
        state = Player.STATE_IDLE
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        removeScreen()
        close()
        vlcPlayer.setEventListener(null)
        vlcPlayer.release()
        vlc.release()
        return done()
    }

    private fun close() {
        warmingUp = false
        redrawing = 0
        vlcPlayer.stop()
        media?.release()
        media = null
        file?.close()
        file = null
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private companion object {
        /** VLC draws its own subtitles, so this is as close as it gets. */
        fun looks(look: SubtitleLook, size: SubtitleSize) = listOf(
            "--freetype-color=${look.text and 0xFFFFFF}",
            "--freetype-rel-fontsize=${(1 / size.height).roundToInt()}",
            "--freetype-background-color=${look.box and 0xFFFFFF}",
            "--freetype-background-opacity=${look.box ushr 24}",
            "--freetype-outline-thickness=${if (look.box == 0) 2 else 0}",
            "--freetype-shadow-opacity=${if (look.box == 0) 128 else 0}",
        )

        const val LONGEST_WARM_UP_MS = 1_500L
        const val CLOSE_MS = 700L
        const val MOST_REPORTS = 20
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_RELEASE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_SET_VIDEO_SURFACE,
        ).build()
    }
}
