package app.ketchi

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException

class Chapter(val start: Long, val name: String)

/** The movie's chapters as JSON, or null if there are none. Call it from a background thread. */
fun readChapters(context: Context, movie: Uri): String? = try {
    context.contentResolver.openFileDescriptor(movie, "r")?.use { Native.chapters(it.fd) }?.takeIf { it != "[]" }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

fun parseChapters(list: String?): List<Chapter> = try {
    val all = JSONArray(list ?: "[]")
    List(all.length()) { all.getJSONObject(it).run { Chapter(getLong("start"), getString("name")) } }
} catch (_: JSONException) {
    emptyList()
}
