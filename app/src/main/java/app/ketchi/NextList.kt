package app.ketchi

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A movie the two of them want to watch. [id] is the same on both phones. */
class NextMovie(val id: String, val title: String, val ours: Boolean)

/** What to watch next. Both phones keep the whole list and tell each other what changes. */
class NextList(context: Context) {
    private val kept = context.getSharedPreferences("next", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<NextMovie> = try {
        val list = JSONArray(kept.getString("movies", "[]"))
        List(list.length()) { list.getJSONObject(it).run { NextMovie(getString("id"), getString("title"), getBoolean("ours")) } }
    } catch (_: JSONException) {
        emptyList()
    }

    @Synchronized
    fun add(movie: NextMovie) = keep(all().filter { it.id != movie.id } + movie)

    @Synchronized
    fun remove(id: String) = keep(all().filter { it.id != id })

    private fun keep(movies: List<NextMovie>) {
        val list = movies.takeLast(MOST).map { JSONObject().put("id", it.id).put("title", it.title).put("ours", it.ours) }
        kept.edit().putString("movies", JSONArray(list).toString()).apply()
    }

    private companion object {
        const val MOST = 200
    }
}
