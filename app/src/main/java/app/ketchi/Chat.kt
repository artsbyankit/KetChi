package app.ketchi

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import org.json.JSONException
import org.json.JSONObject

class ChatLine(val words: String, val ours: Boolean, val at: Long)

/**
 * What the two of them wrote. It is kept only in KetChi's own storage on this phone, which other
 * apps can't read, Android encrypts, and no backup copies to a cloud. Updates keep it; uninstalling
 * KetChi or clearing its data removes it.
 */
class Chat(context: Context) {
    private val file = File(context.filesDir, "chat.jsonl")
    private val writer = Executors.newSingleThreadExecutor() // one after the other, in order

    fun add(words: String, ours: Boolean) {
        val line = JSONObject().put("words", words).put("ours", ours).put("at", System.currentTimeMillis())
        writer.execute {
            try {
                file.appendText("$line\n")
            } catch (_: IOException) {
                // The phone is full. The message itself has still been sent or shown.
            }
        }
    }

    /** Newest first. Call it from a background thread. */
    fun latest(most: Int): List<ChatLine> = writer.submit<List<ChatLine>> {
        if (!file.exists()) return@submit emptyList()
        file.readLines().takeLast(most).asReversed().mapNotNull { line ->
            try {
                JSONObject(line).run { ChatLine(getString("words"), getBoolean("ours"), getLong("at")) }
            } catch (_: JSONException) {
                null // cut off when the phone lost power
            }
        }
    }.get()

    fun deleteAll() = writer.execute { file.delete() }

    fun close() = writer.shutdown()
}
