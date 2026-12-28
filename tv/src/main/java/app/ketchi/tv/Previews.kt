package app.ketchi.tv

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.Executors

/**
 * Small pictures of other places in the movie, for choosing where to jump. Only the place the viewer is at right now is worth
 * the work, so everything they have already passed is skipped. A cheap TV may not manage a second picture beside the movie at
 * all; then it gives up quietly, and the time alone has to do. Main thread only.
 */
class Previews(private val context: Context, private val movie: Movie, private val show: (Bitmap) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor { work ->
        Thread(work, "previews").apply { priority = Thread.MIN_PRIORITY } // the movie comes first
    }
    private val pictures = LruCache<Long, Bitmap>(60)
    private var movieFile: MediaMetadataRetriever? = null // in the background only
    private var failures = 0
    private var busy = false
    private var wanted: Long? = null
    private var closed = false

    /** Shows the picture near [position] as soon as there is one. Returns it at once if it's known. */
    fun want(position: Long): Bitmap? {
        val place = position / GRID_MS
        val known = pictures[place]
        wanted = place.takeIf { known == null }
        work()
        return known
    }

    /** The viewer has arrived, or changed their mind. */
    fun rest() {
        wanted = null
    }

    private fun work() {
        val place = wanted ?: return
        // A partner's movie comes over the internet, and needs all of it for itself.
        if (busy || closed || movie.isTheirs || failures >= MOST_FAILURES) return
        busy = true
        background.execute {
            val picture = read(place * GRID_MS)
            main.post {
                busy = false
                if (picture == null) failures++ else {
                    failures = 0
                    pictures.put(place, picture)
                }
                if (closed) return@post
                if (wanted == place) {
                    wanted = null
                    if (picture != null) show(picture)
                }
                work()
            }
        }
    }

    private fun read(at: Long): Bitmap? = try {
        val file = movieFile ?: MediaMetadataRetriever().also {
            it.setDataSource(context, movie.uri)
            movieFile = it
        }
        val small = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.RGB_565 }
        // The nearest complete picture in the file. Any other would have to be worked out from it first.
        file.getScaledFrameAtTime(at * 1_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, HEIGHT, small)
    } catch (_: RuntimeException) {
        null // a damaged or unusual file, or a TV that can only show one movie at a time
    }

    fun close() {
        closed = true
        wanted = null
        background.execute { movieFile?.release() }
        background.shutdown()
    }

    private companion object {
        const val GRID_MS = 10_000L
        const val WIDTH = 384
        const val HEIGHT = 216
        const val MOST_FAILURES = 5
    }
}
