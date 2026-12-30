package app.ketchi

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.io.IOException

/**
 * Makes a smaller copy of our movie for a partner with slow internet, while both watch. It comes in parts of a quarter of a minute, each a
 * small file of its own, a little ahead of where the partner is. rust/android reads them from [folder] as they are asked for, and
 * writes the part it needs into a file called "want".
 */
@UnstableApi
class LighterCopy(private val context: Context, private val movie: Uri, duration: Long, private val onTrouble: () -> Unit) {
    val count = ((duration + PART_MS - 1) / PART_MS).toInt()
    val folder = File(context.cacheDir, "lighter").apply {
        deleteRecursively() // from another movie
        mkdirs()
    }
    private val thread = HandlerThread("lighter copy").apply { start() }
    private val worker = Handler(thread.looper)
    private var transformer: Transformer? = null
    private var making = -1
    private var failed = 0

    @Volatile
    private var closed = false

    init {
        worker.post(::next)
    }

    /** The part the partner needs comes first, and then the few after it. */
    private fun next() {
        if (closed || making >= 0) return
        val want = wanted()
        val part = (want..want + AHEAD).firstOrNull { it < count && !file(it).exists() }
        if (part == null) {
            worker.postDelayed(::next, 150)
            return
        }
        // They won't come back to what is far behind, and if they do, it is made again.
        folder.listFiles()?.forEach { old -> old.name.removeSuffix(".mp4").toIntOrNull()?.let { if (it < want - BEHIND || it > want + 2 * AHEAD) old.delete() } }
        make(part)
    }

    private fun wanted() = try {
        File(folder, "want").readText().trim().toInt().coerceIn(0, maxOf(0, count - 1))
    } catch (_: IOException) {
        0
    } catch (_: NumberFormatException) {
        0
    }

    private fun file(part: Int) = File(folder, "$part.mp4")

    private fun make(part: Int) {
        making = part
        val unfinished = File(folder, "making")
        val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(part * PART_MS)
            .apply { if (part < count - 1) setEndPositionMs((part + 1) * PART_MS) }.build()
        val began = System.currentTimeMillis()
        transformer = smaller(context, thread.looper)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    making = -1
                    failed = 0
                    if (closed) return
                    // Only whole parts get their name, so nobody reads half of one.
                    unfinished.renameTo(file(part))
                    if (BuildConfig.BUILD_TYPE == "trial" || Log.isLoggable("KetChiLighter", Log.DEBUG)) Log.i("KetChiLighter", "part $part: ${file(part).length()} bytes in ${System.currentTimeMillis() - began} ms, ${result.width}x${result.height}")
                    next()
                }

                override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                    Log.w("KetChi", "part $part of the smaller copy failed", exception)
                    making = -1
                    if (closed) return
                    // Something that this phone can't read, such as DTS sound. Then the partner has to take the original.
                    if (++failed >= TRIES) onTrouble() else worker.postDelayed(::next, 500)
                }
            })
            .build()
            .apply { start(inSmall(MediaItem.Builder().setUri(movie).setClippingConfiguration(clip).build()), unfinished.path) }
    }

    fun close() {
        closed = true
        worker.post {
            transformer?.cancel()
            thread.quitSafely()
            folder.deleteRecursively()
        }
    }

    private companion object {
        const val AHEAD = 6
        const val BEHIND = 4
        const val TRIES = 3
    }
}

/** All of a movie as one smaller file, for sending it ahead. Its [part] goes from 0 to 1. */
@UnstableApi
class SmallerFile(context: Context, movie: Uri, target: File, height: Int = HEIGHT, bits: Int = VIDEO_BITS) {
    private val thread = HandlerThread("smaller file").apply { start() }
    private val worker = Handler(thread.looper)
    private var transformer: Transformer? = null

    @Volatile
    var isBusy = true
        private set

    @Volatile
    var isFine = false
        private set

    @Volatile
    var part = 0f
        private set

    init {
        target.delete()
        worker.post {
            transformer = smaller(context, thread.looper, bits).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) = end(true)
                override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                    Log.w("KetChi", "no smaller copy of this movie", exception)
                    end(false)
                }
            }).build().apply { start(inSmall(MediaItem.fromUri(movie), height), target.path) }
            look()
        }
    }

    private fun look() {
        val progress = ProgressHolder()
        if (transformer?.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE) part = progress.progress / 100f
        if (isBusy) worker.postDelayed(::look, 1_000)
    }

    private fun end(fine: Boolean) {
        isFine = fine
        isBusy = false
        thread.quitSafely()
    }

    fun stop() {
        worker.post {
            transformer?.cancel()
            end(false)
        }
    }
}

private const val HEIGHT = 480
private const val VIDEO_BITS = 750_000
private const val AUDIO_BITS = 96_000

/** How many bytes a movie of this length takes in small, more or less. */
fun smallSize(duration: Long) = duration * (VIDEO_BITS + AUDIO_BITS) / 8_000

@UnstableApi
private fun smaller(context: Context, looper: Looper, bits: Int = VIDEO_BITS) = Transformer.Builder(context)
    .setLooper(looper)
    .setVideoMimeType(MimeTypes.VIDEO_H264)
    .setAudioMimeType(MimeTypes.AUDIO_AAC)
    .setEncoderFactory(
        DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bits).build())
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AUDIO_BITS).build())
            .build(),
    )

@UnstableApi
private fun inSmall(movie: MediaItem, height: Int = HEIGHT) = EditedMediaItem.Builder(movie)
    .setEffects(Effects(listOf<AudioProcessor>(toStereo()), listOf<Effect>(Presentation.createForHeight(height)))).build()

/** Films often have six or eight channels, and phones two ears. Voices are in the third. */
@UnstableApi
private fun toStereo() = ChannelMixingAudioProcessor().apply {
    putChannelMixingMatrix(ChannelMixingMatrix.create(1, 2))
    putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2))
    // front left, front right, middle, bass, and the ones behind
    putChannelMixingMatrix(ChannelMixingMatrix(6, 2, floatArrayOf(.5f, 0f, 0f, .5f, .4f, .4f, .1f, .1f, .25f, 0f, 0f, .25f)))
    putChannelMixingMatrix(ChannelMixingMatrix(8, 2, floatArrayOf(.45f, 0f, 0f, .45f, .4f, .4f, .1f, .1f, .2f, 0f, 0f, .2f, .15f, 0f, 0f, .15f)))
}
