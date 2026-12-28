package app.ketchi.tv

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import app.ketchi.partThere
import java.io.File
import java.io.FileInputStream
import app.ketchi.PARTNER_SCHEME
import app.ketchi.SubtitleFile
import app.ketchi.Unfinished
import app.ketchi.UnfinishedMovie
import app.ketchi.copySubtitles
import app.ketchi.nearbySubtitles
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Calendar

/** One on this TV, or the partner's, which comes from their phone while it plays. */
class Movie(val uri: Uri?, val file: String, val duration: Long) {
    val title: String
    val year: String?
    val isTheirs = uri?.scheme == PARTNER_SCHEME

    init {
        val (title, year) = readable(file)
        this.title = title
        this.year = year
    }

    companion object {
        /** Its [name] is known once the partner has chosen one. */
        fun theirs(context: Context, name: String?) =
            Movie(Uri.parse("$PARTNER_SCHEME://partner/movie"), name ?: context.getString(R.string.movie_theirs), 0)

        /** Where a file's name stops being the movie's. */
        private val technical = Regex(
            "[\\[(]|\\b(\\d{3,4}p|4k|uhd|web|web-?dl|web-?rip|blu-?ray|b[rd]rip|hd-?rip|dvd-?rip|dvd|hdtv|[xh] ?26[45]|hevc|avc|av1|10 ?bit|hdr\\d*|remux|repack|aac.*|dts.*|ddp?\\d.*)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val years = Regex("\\b(19|20)\\d\\d\\b")

        /** Many files are called "The.Movie.2026.1080p.x264-Someone.mkv". Gives the title, and the year if it's there. */
        private fun readable(file: String): Pair<String, String?> {
            val name = file.replace(Regex("\\.[A-Za-z0-9]{2,4}$"), "")
            val dotted = name.count { it == '.' || it == '_' } > name.count { it == ' ' }
            val words = if (dotted) name.replace('.', ' ').replace('_', ' ') else name
            val latest = Calendar.getInstance().get(Calendar.YEAR) + 1
            val end = technical.findAll(words).firstOrNull { it.range.first > 0 && !it.value.startsWith("(") }?.range?.first ?: words.length
            // "Blade Runner 2049 2017" is from 2017, and a movie called "1917" has a title.
            val year = years.findAll(words).lastOrNull { it.range.first in 1 until end && it.value.toInt() <= latest }
            val title = words.take(year?.range?.first ?: end).trim(' ', '-', '(', '[', '.')
            return if (title.isEmpty()) words to null else title to year?.value
        }
    }
}

fun Context.lengthOf(time: Long): String {
    val minutes = ((time + 30_000) / 60_000).toInt()
    return if (minutes < 60) getString(R.string.minutes, minutes) else getString(R.string.hours, minutes / 60, minutes % 60)
}

/** The videos that Android knows of on this TV and on what is plugged into it. */
class Movies(private val context: Context) {
    val permission =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun mayLook() = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Newest first. Call it from a background thread. */
    fun all(): List<Movie> {
        // Android doesn't know the length of every file. Those may be movies too.
        val longEnough = "${MediaStore.Video.Media.DURATION} >= $SHORTEST_MS OR ${MediaStore.Video.Media.DURATION} IS NULL"
        return find(videos, longEnough, "${MediaStore.Video.Media.DATE_ADDED} DESC")
    }

    /** The one they were watching, or null if it's gone. Asked for by its address, Android would also give one from the trash. */
    fun one(uri: Uri): Movie? = if (mayLook()) find(uri, "${MediaStore.MediaColumns.IS_TRASHED} = 0", null).firstOrNull() else null

    /**
     * Subtitles in the folders around the movie. The permission for videos covers those too, except .ass and .ssa. Call it from a
     * background thread.
     */
    fun subtitles(movie: Uri): SubtitleFile? = try {
        val path = context.contentResolver.query(movie, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        path?.let { nearbySubtitles(File(it)) }?.let { copySubtitles(context, Uri.fromFile(it), it.name) }
    } catch (_: IOException) {
        null // no room for a copy
    }

    /** One with exactly this file name, or null. */
    fun named(name: String): Movie? =
        if (mayLook()) find(videos, "${MediaStore.Video.Media.DISPLAY_NAME} = ?", null, name).firstOrNull() else null

    private fun find(where: Uri, which: String?, order: String?, vararg values: String): List<Movie> {
        val columns = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION)
        return context.contentResolver.query(where, columns, which, values, order)?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(Movie(ContentUris.withAppendedId(videos, rows.getLong(0)), rows.getString(1) ?: continue, rows.getLong(2)))
                }
            }
        }.orEmpty()
    }

    /**
     * How much of a movie is really here, from 0 to 1. Android on some TVs claims that a half finished download takes its full
     * room. So this also looks at a hundred places: a finished film never has long stretches of nothing. Call it from a
     * background thread.
     */
    fun partHere(movie: Movie): Float {
        val uri = movie.uri?.takeUnless { movie.isTheirs } ?: return 1f
        val empty = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
                val piece = ByteBuffer.allocate(4096)
                FileInputStream(file.fileDescriptor).channel.let { channel ->
                    (0 until 100L).count { place ->
                        piece.clear()
                        channel.read(piece, channel.size() / 100 * place) == piece.capacity() && piece.array().all { it == 0.toByte() }
                    }
                }
            } ?: 0
        } catch (_: IOException) {
            0
        } catch (_: SecurityException) {
            0
        }
        // One empty place can be a coincidence.
        return minOf(partThere(context, uri), if (empty > 1) 1 - empty / 100f else 1f)
    }

    /** A picture from the movie. Call it from a background thread. */
    fun picture(movie: Movie): Bitmap? = try {
        movie.uri?.let { context.contentResolver.loadThumbnail(it, Size(480, 270), null) }
    } catch (_: IOException) {
        null
    }

    private companion object {
        val videos: Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        const val SHORTEST_MS = 60_000
    }
}

/** How far they got in each movie, and which ones they still want to finish. The rules for that are the phone app's. */
class Places(context: Context) {
    private val kept = context.getSharedPreferences("positions", Context.MODE_PRIVATE)
    private val unfinished = Unfinished(kept)

    /** The partner's movie may have become one on this TV since. */
    fun of(movie: Movie): Long =
        unfinished.all().find { it.name == movie.file }?.position ?: kept.getLong(movie.uri.toString(), 0)

    /** How much of it they have seen, from 0 to 1. */
    fun part(movie: Movie): Float = if (movie.duration <= 0) 0f else (of(movie).toFloat() / movie.duration).coerceIn(0f, 1f)

    /** A finished movie starts from the beginning next time. */
    fun keep(movie: Movie, position: Long, length: Long) {
        val uri = movie.uri ?: return
        unfinished.left(UnfinishedMovie(uri, movie.file, position, length))
        val goesOn = unfinished.all().any { it.uri == uri }
        if (!movie.isTheirs) kept.edit().putLong(uri.toString(), if (goesOn) position else 0).apply()
    }

    /** The newest one that can be opened now. The partner's own needs them, unless all of it has come to this TV. */
    fun last(movies: Movies, theirs: String?): Movie? = unfinished.all().firstNotNullOfOrNull {
        when {
            it.uri.scheme != PARTNER_SCHEME -> movies.one(it.uri)?.takeIf { found -> found.file == it.name }
            else -> movies.named(it.name) ?: if (it.name == theirs) Movie(it.uri, it.name, it.duration) else null
        }
    }
}
