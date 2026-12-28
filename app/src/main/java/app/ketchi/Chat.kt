package app.ketchi

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import org.json.JSONException
import org.json.JSONObject

/** [id] is the same on both phones. Messages from before 0.1.5 have none. */
class ChatLine(
    val id: String,
    val words: String,
    val ours: Boolean,
    val at: Long,
    var loved: Boolean = false,
    /** Spoken instead of written. The sound is in [Chat.voiceFile]. */
    val voice: VoiceShape? = null,
)

/**
 * What the two of them wrote. It is kept only in KetChi's own storage on this phone, which other
 * apps can't read, Android encrypts, and no backup copies to a cloud. Updates keep it; uninstalling
 * KetChi or clearing its data removes it.
 */
class Chat(context: Context) {
    private val file = File(context.filesDir, "chat.jsonl")
    private val voices = File(context.filesDir, "voice")
    private val writer = Executors.newSingleThreadExecutor() // one after the other, in order

    fun add(line: ChatLine) = append(
        JSONObject().put("id", line.id).put("words", line.words).put("ours", line.ours).put("at", line.at)
            .apply { if (line.voice != null) put("voice", line.voice.toString()) },
    )

    /** Gives a message a heart, or takes it back. */
    fun love(id: String, on: Boolean) = append(JSONObject().put("love", id).put("on", on))

    private fun append(line: JSONObject) {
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
        val lines = mutableListOf<ChatLine>()
        for (line in file.readLines()) {
            try {
                val json = JSONObject(line)
                if (json.has("love")) {
                    lines.findLast { it.id == json.getString("love") }?.loved = json.getBoolean("on")
                } else {
                    lines += json.run { 
                        ChatLine(
                            optString("id"), getString("words"), getBoolean("ours"), getLong("at"),
                            voice = VoiceShape.of(optString("voice")),
                        )
                    }
                }
            } catch (_: JSONException) {
                // Cut off when the phone lost power.
            }
        }
        lines.takeLast(most).asReversed()
    }.get()

    fun voiceFile(id: String) = File(voices.apply(File::mkdirs), "$id.ogg")

    fun deleteAll() = writer.execute {
        file.delete()
        voices.deleteRecursively()
    }

    fun close() = writer.shutdown()
}
