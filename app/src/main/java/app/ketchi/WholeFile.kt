package app.ketchi

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import java.io.IOException

/**
 * How much of a movie is really there, from 0 to 1. Some downloaders give a file its full size at the start and fill it
 * later. If they stop, it looks complete, and the movie breaks off in the middle. 1 when it can't be told. Call it from a
 * background thread.
 */
fun partThere(context: Context, movie: Uri): Float = try {
    context.contentResolver.openFileDescriptor(movie, "r")?.use { file ->
        val size = file.statSize
        // Android doesn't tell apps how much room a file really takes, so look into it here and there. A real movie never
        // has thousands of zeros in a row.
        if (size < LEAST) return@use 1f
        val look = ByteArray(4096)
        val there = (0 until LOOKS).count { index ->
            val count = Os.pread(file.fileDescriptor, look, 0, look.size, size / LOOKS * index + size / LOOKS / 2)
            (0 until count).any { look[it] != 0.toByte() }
        }
        there / LOOKS.toFloat()
    } ?: 1f
} catch (_: IOException) {
    1f
} catch (_: SecurityException) {
    1f
} catch (_: ErrnoException) {
    1f // a provider that only hands out one byte after the other
} catch (_: IllegalArgumentException) {
    1f
}

private const val LOOKS = 100
private const val LEAST = 10_000_000L

/** Below this, something is missing. */
const val WHOLE = 0.97f
