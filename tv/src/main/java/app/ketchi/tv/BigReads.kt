package app.ketchi.tv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec

/**
 * Reads a file in large pieces. The player asks for the index of an MKV a few bytes at a time, and each of those is a
 * trip through Android: a 4K movie with many subtitles took six seconds to open on a cheap TV.
 */
@UnstableApi
class BigReads(private val file: DataSource) : DataSource by file {
    private val piece = ByteArray(64 * 1024)
    private var at = 0
    private var end = 0

    override fun open(dataSpec: DataSpec): Long {
        at = 0
        end = 0
        return file.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (at == end) {
            if (length >= piece.size) return file.read(buffer, offset, length)
            val count = file.read(piece, 0, piece.size)
            if (count == C.RESULT_END_OF_INPUT) return count
            at = 0
            end = count
        }
        val count = minOf(length, end - at)
        piece.copyInto(buffer, offset, at, at + count)
        at += count
        return count
    }

    // Kotlin would leave this one to the interface instead of the file.
    override fun getResponseHeaders(): Map<String, List<String>> = file.responseHeaders
}
