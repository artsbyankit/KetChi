package app.ketchi

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONException
import org.json.JSONObject

/** Asks GitHub at most once a day whether there is a newer KetChi. It sends nothing about the viewer. */
object Updates {
    const val DOWNLOAD = "https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi.apk"
    private const val LATEST = "https://api.github.com/repos/artsbyankit/KetChi/releases/latest"
    private const val DAY_MS = 24 * 60 * 60_000L

    /** The newer version's name, or null. Call it from a background thread. */
    fun newer(context: Context, now: Boolean = false): String? {
        val kept = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val time = System.currentTimeMillis()
        if (now || time - kept.getLong("asked", 0) !in 0..DAY_MS) {
            val latest = ask()
            if (latest != null) kept.edit().putLong("asked", time).putString("latest", latest).apply()
        }
        return kept.getString("latest", null)?.takeIf { isNewer(it, BuildConfig.VERSION_NAME) }
    }

    private fun ask(): String? = try {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("User-Agent", "KetChi")
        val answer = connection.inputStream.bufferedReader().use { it.readText() }
        JSONObject(answer).getString("tag_name").removePrefix("v").takeIf { it.matches(Regex("[0-9]+(\\.[0-9]+)*")) }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun isNewer(one: String, other: String): Boolean {
        val (a, b) = listOf(one, other).map { version -> version.split('.').map { it.toIntOrNull() ?: 0 } }
        for (index in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(index) { 0 } - b.getOrElse(index) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }
}
