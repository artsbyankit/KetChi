package app.ketchi

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri

/** How much of the picture's height is black at the top and at the bottom, because the bars are part of the film itself. */
class Bars(val top: Float, val bottom: Float)

/** Looks at a few pictures of the film. Null when there are no bars, or Android can't look into it. Call it from a background thread. */
fun blackBars(context: Context, movie: Uri): Bars? {
    val file = MediaMetadataRetriever()
    return try {
        file.setDataSource(context, movie)
        val length = file.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
        // A dark scene looks like a larger bar, so the smallest one that is seen counts.
        val seen = PLACES.mapNotNull { place ->
            file.getScaledFrameAtTime((length * place).toLong() * 1_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, HEIGHT)?.let(::barsIn)
        }
        if (seen.size < 2) return null
        val bars = Bars(seen.minOf(Bars::top), seen.minOf(Bars::bottom))
        bars.takeIf { it.top >= LEAST && it.bottom >= LEAST && it.top + it.bottom <= MOST }
    } catch (_: RuntimeException) {
        null
    } finally {
        try {
            file.release()
        } catch (_: Exception) {
            // It is gone either way.
        }
    }
}

/** Null when nearly all of it is dark, as that says nothing. */
private fun barsIn(picture: Bitmap): Bars? {
    val height = picture.height
    val row = IntArray(picture.width)
    fun isBlack(y: Int): Boolean {
        picture.getPixels(row, 0, picture.width, 0, y, picture.width, 1)
        // A few bright dots can be noise from the compression.
        return row.count { (it shr 16 and 0xFF) + (it shr 8 and 0xFF) + (it and 0xFF) > 3 * BLACK } <= picture.width / 40
    }
    val top = (0 until height).firstOrNull { !isBlack(it) } ?: return null
    val bottom = (0 until height).firstOrNull { !isBlack(height - 1 - it) } ?: return null
    if (top + bottom > height * MOST) return null
    return Bars(top.toFloat() / height, bottom.toFloat() / height)
}

private val PLACES = listOf(0.15f, 0.27f, 0.39f, 0.5f, 0.61f, 0.73f)
private const val WIDTH = 320
private const val HEIGHT = 180
private const val BLACK = 26
private const val LEAST = 0.02f
private const val MOST = 0.6f
