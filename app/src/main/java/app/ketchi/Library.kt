package app.ketchi

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Size
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** A video found on this phone. */
class FoundMovie(val uri: Uri, val name: String, val size: Long, val duration: Long)

/** Finds movies and subtitles, so nobody has to know where their downloads went. */
class Library(private val context: Context) {
    /** Files already compared with the partner's movie, so each is only read once. */
    private val fingerprints = mutableMapOf<String, String?>()

    /** Subtitles aren't media to Android, so finding them takes access to all files. */
    fun canSearch(): Boolean = Environment.isExternalStorageManager()

    fun movies(): List<FoundMovie> {
        val columns = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DURATION,
        )
        val videos = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val newestFirst = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        val longEnough = "${MediaStore.Video.Media.DURATION} >= $SHORTEST_MS"
        return context.contentResolver.query(videos, columns, longEnough, null, newestFirst)?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val uri = ContentUris.withAppendedId(videos, rows.getLong(0))
                    add(FoundMovie(uri, rows.getString(1) ?: continue, rows.getLong(2), rows.getLong(3)))
                }
            }
        }.orEmpty()
    }

    /** A picture from the movie. Call it from a background thread. */
    fun picture(movie: FoundMovie): Bitmap? = try {
        context.contentResolver.loadThumbnail(movie.uri, Size(448, 256), null)
    } catch (_: IOException) {
        null
    }

    /** The partner's movie, if it's on this phone too, under any name. Call it from a background thread. */
    fun find(theirs: MovieInfo): FoundMovie? = movies().firstOrNull { movie ->
        val couldBe = theirs.duration == null || kotlin.math.abs(movie.duration - theirs.duration) < 2_000
        couldBe && fingerprints.getOrPut("${movie.uri} ${movie.size}") {
            try {
                context.contentResolver.openFileDescriptor(movie.uri, "r")?.use { Native.fingerprint(it.fd) }
            } catch (_: FileNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            }
        } == theirs.fingerprint
    }

    /** Subtitles named like the movie, anywhere on the phone; or the only ones beside it. */
    fun subtitlesFor(movie: Uri, name: String): SubtitleFile? {
        val beside = fileOf(movie)?.parentFile?.listFiles().orEmpty().filter(File::isFile)
        return pick(name, beside) ?: pick(name, allSubtitles())
    }

    private fun pick(movie: String, files: List<File>): SubtitleFile? =
        files.getOrNull(Native.pickSubtitles(movie, files.map(File::getName).toTypedArray()))
            ?.let { SubtitleFile(Uri.fromFile(it), it.name) }

    private fun allSubtitles(): List<File> {
        val path = MediaStore.Files.FileColumns.DATA
        val isSubtitles = SUBTITLES.joinToString(" OR ") { "$path LIKE '%.$it'" }
        val files = MediaStore.Files.getContentUri("external")
        return context.contentResolver.query(files, arrayOf(path), isSubtitles, null, null)?.use { rows ->
            buildList { while (rows.moveToNext()) add(File(rows.getString(0) ?: continue)) }
        }.orEmpty().filter(File::isFile)
    }

    private fun fileOf(movie: Uri): File? {
        val path = MediaStore.MediaColumns.DATA
        val media = when {
            movie.authority == MediaStore.AUTHORITY -> movie
            else -> try {
                MediaStore.getMediaUri(context, movie)
            } catch (_: Exception) {
                null // it isn't in Android's own storage
            }
        } ?: return null
        return context.contentResolver.query(media, arrayOf(path), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?.let(::File)
    }

    /** Deletes the movie for good. Only call this after the viewer said yes to this very movie. */
    fun delete(movie: Uri): Boolean {
        val file = if (canSearch()) fileOf(movie) else null
        if (file != null) {
            if (!file.delete()) return false
            MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)
            return true
        }
        return try {
            DocumentsContract.deleteDocument(context.contentResolver, movie)
        } catch (_: Exception) {
            false // whoever gave us the file doesn't let us
        }
    }

    companion object {
        const val SHORTEST_MS = 60_000
        val SUBTITLES = listOf("srt", "vtt", "ass", "ssa")

        /** Android asks for this on a settings page. */
        fun accessSettings(context: Context) = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"),
        )
    }
}
