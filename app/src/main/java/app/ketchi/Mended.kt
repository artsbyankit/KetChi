package app.ketchi

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import org.json.JSONArray

/** A damaged place in a movie. The movie stops at [from] and goes on at [to], or never. See mend.rs in rust/core. */
class MovieGap(val at: Long, val patch: ByteArray, val from: Long, val to: Long?)

/** Reads through the movie once. Empty if nothing can be done. Call it from a background thread. */
fun findGaps(context: Context, movie: Uri): List<MovieGap> = try {
    val json = context.contentResolver.openFileDescriptor(movie, "r")?.use { Native.gaps(it.fd) }
    val all = JSONArray(json ?: "[]")
    List(all.length()) { index ->
        val gap = all.getJSONObject(index)
        val patch = gap.getJSONArray("patch")
        MovieGap(
            at = gap.getLong("at"),
            patch = ByteArray(patch.length()) { patch.getInt(it).toByte() },
            from = gap.getLong("from"),
            to = if (gap.isNull("to")) null else gap.getLong("to"),
        )
    }.flatMap { it.inSmallParts() }
} catch (_: IOException) {
    emptyList()
} catch (_: SecurityException) {
    emptyList()
}

/** How many bytes the empty element in place of the gap takes. See `void` in mend.rs for the two ways it is written. */
val MovieGap.length: Long
    get() = if (patch.size != EMPTY_BYTES) 2L + (patch[1].toInt() and 0x7F)
    else EMPTY_BYTES + (2 until EMPTY_BYTES).fold(0L) { length, at -> length shl 8 or (patch[at].toLong() and 0xFF) }

/**
 * Media3 counts what it skips in 32 bits, so an empty element of 2 GB or more sends it to the wrong place. Large gaps, as in
 * half finished downloads of big movies, become several empty elements, one after the other.
 */
private fun MovieGap.inSmallParts(): List<MovieGap> {
    if (!isEmpty) return listOf(this)
    val whole = length
    val parts = mutableListOf<MovieGap>()
    var done = 0L
    while (done < whole) {
        // What remains has to have room for an element of its own.
        val part = if (whole - done <= PART_BYTES + EMPTY_BYTES) whole - done else PART_BYTES
        parts += MovieGap(at + done, empty(part) ?: break, from, to)
        done += part
    }
    return parts
}

/** An empty element that takes [length] bytes in all. One byte alone can't be one. */
private fun empty(length: Long): ByteArray? = when {
    length < 2 -> null
    length <= 100 -> byteArrayOf(EMPTY, (0x80 or (length - 2).toInt()).toByte())
    else -> ByteArray(EMPTY_BYTES) { at ->
        when (at) {
            0 -> EMPTY
            1 -> 1 // the length follows in 7 bytes
            else -> ((length - EMPTY_BYTES) shr 8 * (EMPTY_BYTES - 1 - at)).toByte()
        }
    }
}

/** What a player finds that begins to read at [position], as it does after a jump. That may be in the middle of a gap. */
private fun MovieGap.from(position: Long): List<MovieGap> {
    if (!isEmpty || position <= at || position >= at + length) return listOf(this)
    return listOfNotNull(empty(at + length - position)?.let { MovieGap(position, it, from, to) })
}

/** Whether nothing is there. Otherwise it is a new table of contents or what points to it, see mend.rs. */
private val MovieGap.isEmpty get() = patch[0] == EMPTY
private val MovieGap.isTable get() = patch[0] == TABLE

private const val TABLE = 0x1C.toByte()
private const val EMPTY = 0xEC.toByte()
private const val EMPTY_BYTES = 9
private const val PART_BYTES = 1_000_000_000L

/** The gap that playing got stuck in at [position], if that is the reason. */
fun List<MovieGap>.around(position: Long) = lastOrNull { position >= it.from - 500 && (it.to == null || position < it.to) }

/** Shows the player an empty place instead of each damaged one. The file itself stays as it is. */
@UnstableApi
class Mended(private val files: DataSource.Factory, private val gaps: () -> List<MovieGap>) : DataSource.Factory {
    override fun createDataSource(): DataSource {
        val file = files.createDataSource()
        return object : DataSource by file {
            private var at = 0L
            private var ahead = emptyList<MovieGap>()

            /** Follows right behind the end of the file. */
            private var table: MovieGap? = null
            private var inTable = false

            override fun open(dataSpec: DataSpec): Long {
                at = dataSpec.position
                // Subtitles beside the movie come through here too, and nothing is wrong with those.
                val isMovie = !SubtitleFile(dataSpec.uri, dataSpec.uri.lastPathSegment.orEmpty()).isSupported
                val (tables, others) = (if (isMovie) gaps() else emptyList()).partition { it.isTable }
                ahead = others.flatMap { it.from(at) }
                val table = tables.firstOrNull().takeIf { dataSpec.length == C.LENGTH_UNSET.toLong() }
                this.table = table
                inTable = table != null && at >= table.at
                if (table != null && inTable) {
                    // The file has nothing there, but still has to be open.
                    file.open(dataSpec.buildUpon().setPosition(table.at - 1).build())
                    return table.at + table.patch.size - at
                }
                val length = file.open(dataSpec)
                return if (table == null || length == C.LENGTH_UNSET.toLong()) length else length + table.patch.size
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                val count = if (inTable) C.RESULT_END_OF_INPUT else file.read(buffer, offset, length)
                if (count == C.RESULT_END_OF_INPUT) return readTable(buffer, offset, length)
                for (gap in ahead) {
                    val first = maxOf(at, gap.at)
                    val last = minOf(at + count, gap.at + gap.patch.size)
                    if (first < last) gap.patch.copyInto(buffer, offset + (first - at).toInt(), (first - gap.at).toInt(), (last - gap.at).toInt())
                }
                at += count
                return count
            }

            private fun readTable(buffer: ByteArray, offset: Int, length: Int): Int {
                val table = table ?: return C.RESULT_END_OF_INPUT
                inTable = true
                val from = (at - table.at).toInt()
                val count = minOf(length, table.patch.size - from)
                if (from < 0 || count <= 0) return C.RESULT_END_OF_INPUT
                table.patch.copyInto(buffer, offset, from, from + count)
                at += count
                return count
            }

            // Kotlin would leave this one to the interface instead of the file.
            override fun getResponseHeaders(): Map<String, List<String>> = file.responseHeaders
        }
    }
}
