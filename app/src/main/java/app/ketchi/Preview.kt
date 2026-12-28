package app.ketchi

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.Executors

/**
 * Small pictures of the movie for choosing a place on the time bar. The nearest complete picture in the file is good
 * enough, and only the latest wish counts. [close] it with the movie.
 */
class Preview(private val context: Context, private val movie: Uri, private val shown: (Bitmap) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { work -> Thread(work, "preview").apply { priority = Thread.MIN_PRIORITY } }
    private val known = LruCache<Long, Bitmap>(40)
    private var file: MediaMetadataRetriever? = null
    private var failures = 0

    @Volatile
    private var wanted = -1L

    fun show(position: Long) {
        val step = position / EVERY_MS
        if (step == wanted) return
        wanted = step
        known.get(step)?.let { return shown(it) }
        if (failures > 4) return // a format that Android can't look into
        worker.execute {
            if (wanted != step) return@execute // the finger is somewhere else by now
            val picture = try {
                val file = file ?: MediaMetadataRetriever().also {
                    it.setDataSource(context, movie)
                    file = it
                }
                file.getScaledFrameAtTime((step * EVERY_MS + EVERY_MS / 2) * 1_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, HEIGHT)
            } catch (_: RuntimeException) {
                null
            }
            if (picture == null) failures++ else known.put(step, picture)
            main.post { if (wanted == step && picture != null) shown(picture) }
        }
    }

    fun close() {
        wanted = -1
        worker.execute { file?.release() }
        worker.shutdown()
    }

    private companion object {
        const val EVERY_MS = 10_000L
        const val WIDTH = 480
        const val HEIGHT = 270
    }
}
