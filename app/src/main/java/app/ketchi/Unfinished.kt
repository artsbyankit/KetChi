package app.ketchi

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A movie that somebody had to leave, to be watched another day. */
class UnfinishedMovie(val uri: Uri, val name: String, val position: Long, val duration: Long)

/** The newest first. It survives restarts. The TV and the web version follow the same rules. */
class Unfinished(private val prefs: SharedPreferences) {
    fun all(): List<UnfinishedMovie> = try {
        val saved = JSONArray(prefs.getString(KEY, "[]"))
        List(saved.length()) { index ->
            val one = saved.getJSONObject(index)
            UnfinishedMovie(Uri.parse(one.getString("uri")), one.getString("name"), one.getLong("position"), one.getLong("duration"))
        }
    } catch (_: JSONException) {
        emptyList()
    }

    /** Where they are now. Someone who has only just begun, or has seen all but the credits, has nothing to go on with. */
    fun left(movie: UnfinishedMovie) {
        val rest = movie.duration - movie.position
        val worthIt = movie.position >= BEGUN_MS && rest >= if (movie.duration < SHORT_MS) SHORT_REST_MS else REST_MS
        val others = all().filter { it.uri != movie.uri && it.name != movie.name }
        save(if (worthIt) (listOf(movie) + others).take(MOST) else others)
    }

    fun forget(uri: Uri) = save(all().filter { it.uri != uri })

    /** Not just the newest, or the one before it would take its place. */
    fun forgetAll() = save(emptyList())

    private fun save(movies: List<UnfinishedMovie>) {
        val all = JSONArray()
        for (movie in movies) {
            all.put(
                JSONObject().put("uri", movie.uri.toString()).put("name", movie.name)
                    .put("position", movie.position).put("duration", movie.duration),
            )
        }
        prefs.edit().putString(KEY, all.toString()).apply()
    }

    private companion object {
        const val KEY = "unfinished"
        const val MOST = 5
        const val BEGUN_MS = 30_000L
        const val REST_MS = 3 * 60_000L
        const val SHORT_MS = 10 * 60_000L
        const val SHORT_REST_MS = 10_000L
    }
}
