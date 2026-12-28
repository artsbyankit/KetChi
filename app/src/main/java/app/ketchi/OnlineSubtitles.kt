package app.ketchi

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Subtitles that OpenSubtitles.com has. [fits] means they were made for exactly this file, so they come at the right moment. */
class OnlineSubtitles(
    val file: Long, val language: String, val name: String, val downloads: Int, val fits: Boolean,
    /** Also tells what can be heard. */
    val sounds: Boolean,
)

sealed interface OnlineAnswer<out T> {
    class Found<T>(val it: T) : OnlineAnswer<T>
    data object NoInternet : OnlineAnswer<Nothing>

    /** A few downloads a day are free. [again] is when there are more, in their words, or empty. */
    class Enough(val again: String) : OnlineAnswer<Nothing>
    data object Trouble : OnlineAnswer<Nothing>
}

/**
 * Looks for subtitles on OpenSubtitles.com, as VLC does, and only when the viewer asks for it. They see the movie's name, a number
 * worked out from the file, and this device's internet address. What we get is for whoever asked: their rules don't allow passing it on.
 * Call everything from a background thread.
 */
object OnlineSubtitlesSearch {
    const val HOME = "https://www.opensubtitles.com"

    /** Every app needs its own key. Whoever builds KetChi without one doesn't see the button. */
    val isPossible get() = BuildConfig.SUBTITLES_SEAL.isNotEmpty()

    private const val TIMEOUT_MS = 12_000
    private const val PART = 65_536L
    private const val MOST_BYTES = 1024 * 1024
    private val EPISODE = Regex("(?i)\\bs(\\d{1,2})[ ._-]?e(\\d{1,3})\\b|\\b(\\d{1,2})x(\\d{2,3})\\b")

    /** The languages of this device first, and English, which has the most. */
    fun languages(): List<String> {
        val ours = android.content.res.Resources.getSystem().configuration.locales
        return (List(ours.size()) { codeOf(ours[it]) } + "en").distinct()
    }

    /** Their codes are the usual ones, except for a few that come in two kinds. */
    fun codeOf(locale: Locale) = when (locale.language) {
        "pt" -> if (locale.country == "BR") "pt-br" else "pt-pt"
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "zh-tw" else "zh-cn"
        "in" -> "id"
        "iw" -> "he"
        "nb", "nn" -> "no"
        "fil" -> "tl"
        else -> locale.language
    }

    fun nameOf(code: String): String = Locale.forLanguageTag(code).displayName.replaceFirstChar(Char::uppercase)

    /** Everything Android has a name for, in the viewer's own alphabet. */
    fun allLanguages(): List<String> = Locale.getISOLanguages().filter { it.length == 2 && it !in setOf("pt", "zh", "in", "iw", "nb", "nn") }
        .plus(listOf("pt-br", "pt-pt", "zh-cn", "zh-tw", "no")).distinct()
        .filter { nameOf(it).lowercase() != it }.sortedWith(compareBy(java.text.Collator.getInstance()) { nameOf(it) })

    /**
     * [movie] is the file, if it is on this device. The number from it finds subtitles for exactly this file; the name finds the rest.
     */
    fun search(context: Context, movie: Uri?, name: String, language: String): OnlineAnswer<List<OnlineSubtitles>> {
        val episode = EPISODE.find(name)
        // "Some.Show.S02E05.1080p.mkv" is the fifth episode of "Some Show".
        val (title, year) = titleAndYear(if (episode != null && episode.range.first > 0) name.take(episode.range.first) + ".mkv" else name)
        // In alphabetical order and in small letters, or their server answers only with a detour.
        val about = sortedMapOf("languages" to language, "query" to title.lowercase())
        movie?.let { hash(context, it) }?.let { about["moviehash"] = it }
        if (episode != null) {
            val numbers = episode.groupValues.drop(1).filter(String::isNotEmpty).map(String::toInt)
            about["season_number"] = numbers[0].toString()
            about["episode_number"] = numbers[1].toString()
        } else if (year != null) {
            about["year"] = year
        }
        val query = about.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        return talk(context, "subtitles?$query", null) { answer ->
            val data = answer.getJSONArray("data")
            List(data.length()) { data.getJSONObject(it).getJSONObject("attributes") }.mapNotNull { one ->
                val file = one.getJSONArray("files").optJSONObject(0) ?: return@mapNotNull null
                val called = one.optString("release").ifBlank { file.optString("file_name") }.trim()
                val about = one.optJSONObject("feature_details")
                val movies = listOf("title", "movie_name", "parent_title").joinToString(" ") { about?.optString(it).orEmpty() }
                // Some people have put subtitles of quite another movie under a file's number.
                isAbout(title, "$movies $called") to OnlineSubtitles(
                    file.getLong("file_id"), one.optString("language", language), called.ifEmpty { title }, one.optInt("download_count"),
                    one.optBoolean("moviehash_match"), one.optBoolean("hearing_impaired"),
                )
            }.sortedWith(
                compareByDescending<Pair<Boolean, OnlineSubtitles>> { it.first }.thenByDescending { it.second.fits }.thenByDescending { it.second.downloads },
            ).let { all -> if (all.any { it.first }) all.filter { it.first } else all }.map { it.second }.take(MOST)
        }
    }

    /** Whether they have a word in common, other than "the". Titles that are only a number or two letters count as they are. */
    private fun isAbout(title: String, other: String): Boolean {
        fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in SMALL }.toSet()
        val ours = words(title)
        val theirs = words(other)
        return ours.isEmpty() || ours.count { it in theirs } * 2 >= ours.size
    }

    /** Fetches them into a file of their own. */
    fun fetch(context: Context, which: OnlineSubtitles): OnlineAnswer<File> {
        val place = talk(context, "download", JSONObject().put("file_id", which.file).put("sub_format", "srt")) { it.getString("link") }
        if (place !is OnlineAnswer.Found) return place as OnlineAnswer<Nothing>
        return try {
            val connection = open(place.it)
            val content = connection.inputStream.use { it.readNBytesUpTo(MOST_BYTES + 1) }
            if (connection.responseCode != 200 || content.isEmpty() || content.size > MOST_BYTES) return OnlineAnswer.Trouble
            val file = File(context.cacheDir, "online.srt")
            file.writeBytes(content)
            OnlineAnswer.Found(file)
        } catch (_: IOException) {
            OnlineAnswer.NoInternet
        }
    }

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
        // They ask for a name and a version in just this way.
        setRequestProperty("User-Agent", "KetChi v${BuildConfig.VERSION_NAME}")
    }

    /** Opens the seal with the signature of this very app, see build.gradle.kts. */
    private fun key(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        val certificate = info?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: return ""
        val signature = sha256(certificate).joinToString("") { "%02x".format(it) }
        val pad = sha256("subtitles $signature".toByteArray())
        val sealed = BuildConfig.SUBTITLES_SEAL.chunked(2).map { it.toInt(16) }
        // In a changed copy only nonsense comes out, which can't even be sent.
        return String(CharArray(sealed.size) { (sealed[it] xor (pad[it % pad.size].toInt() and 0xFF)).toChar() }).filter { it in '!'..'~' }
    }

    private fun sha256(of: ByteArray) = MessageDigest.getInstance("SHA-256").digest(of)

    private fun <T> talk(context: Context, what: String, send: JSONObject?, read: (JSONObject) -> T): OnlineAnswer<T> = try {
        val connection = open("${BuildConfig.SUBTITLES_AT}/$what")
        connection.setRequestProperty("Api-Key", key(context))
        connection.setRequestProperty("Accept", "application/json")
        if (send != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(send.toString().toByteArray()) }
        }
        val code = connection.responseCode
        val words = (if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        when (code) {
            200 -> OnlineAnswer.Found(read(JSONObject(words)))
            // No downloads left today. 429 is something else: too many questions at once.
            406 -> OnlineAnswer.Enough(runCatching { JSONObject(words).optString("reset_time") }.getOrDefault(""))
            else -> OnlineAnswer.Trouble
        }
    } catch (_: IOException) {
        OnlineAnswer.NoInternet
    } catch (_: JSONException) {
        OnlineAnswer.Trouble
    }

    private fun java.io.InputStream.readNBytesUpTo(most: Int): ByteArray {
        val all = java.io.ByteArrayOutputStream()
        val part = ByteArray(16 * 1024)
        while (all.size() < most) {
            val count = read(part, 0, minOf(part.size, most - all.size()))
            if (count < 0) break
            all.write(part, 0, count)
        }
        return all.toByteArray()
    }

    private fun hash(context: Context, movie: Uri): String? = try {
        context.contentResolver.openFileDescriptor(movie, "r")?.use(::hash)
    } catch (_: Exception) {
        null // the name has to do
    }

    /** The recipe all players share: the size, plus the first and the last 64 KiB read as numbers. */
    private fun hash(file: ParcelFileDescriptor): String? {
        val size = file.statSize
        if (size < PART) return null
        var sum = size
        FileInputStream(file.fileDescriptor).channel.let { channel ->
            for (from in longArrayOf(0, size - PART)) {
                val part = ByteBuffer.allocate(PART.toInt()).order(ByteOrder.LITTLE_ENDIAN)
                while (part.hasRemaining()) if (channel.read(part, from + part.position()) < 0) return null
                part.flip()
                while (part.hasRemaining()) sum += part.getLong()
            }
        }
        return "%016x".format(sum)
    }

    private const val MOST = 40
    private val SMALL = setOf("the", "a", "an", "of", "and", "in", "to")
}
