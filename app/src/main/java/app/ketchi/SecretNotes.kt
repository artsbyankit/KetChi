package app.ketchi

import android.content.Context
import android.util.Base64
import java.io.File
import java.io.IOException
import kotlin.math.abs
import org.json.JSONException
import org.json.JSONObject

/** Words or a voice that wait at a place in a movie until the partner gets there. [print] is the movie's fingerprint. */
class SecretNote(val id: String, val at: Long, val duration: Long, val print: String, val words: String, val voice: VoiceShape?) {
    /** The same file, or another copy that is as long. */
    fun isIn(duration: Long, print: String?) = this.print.isNotEmpty() && this.print == print || abs(this.duration - duration) < 1_000

    fun toJson(): JSONObject = JSONObject().put("at", at).put("duration", duration).put("print", print).put("words", words)
        .put("voice", voice?.toString().orEmpty())

    companion object {
        fun of(id: String, json: JSONObject) = SecretNote(
            id, json.getLong("at"), json.getLong("duration"), json.optString("print"),
            json.getString("words").take(MOST_LETTERS), VoiceShape.of(json.optString("voice")),
        )

        const val MOST_LETTERS = 300
    }
}

/**
 * The notes that nobody has found yet, those from the partner and our own. A found one becomes an ordinary message on both
 * phones. Nothing tells the viewer about a note before its scene comes: that is what makes it a secret.
 */
class SecretNotes(context: Context, private val chat: Chat) {
    private val folder = File(context.filesDir, "secrets").apply(File::mkdirs)
    private val theirs: MutableMap<String, SecretNote> by lazy { read(THEIRS) }

    private fun read(whose: String) = folder.listFiles().orEmpty().filter { it.name.endsWith(whose) }.mapNotNull { file ->
        try {
            val id = file.name.removeSuffix(whose)
            id to SecretNote.of(id, JSONObject(file.readText()))
        } catch (_: JSONException) {
            null // cut off when the phone lost power
        } catch (_: IOException) {
            null
        }
    }.toMap().toMutableMap()

    private fun keep(note: SecretNote, whose: String, sound: ByteArray?) {
        try {
            sound?.let(chat.voiceFile(note.id)::writeBytes)
            File(folder, note.id + whose).writeText(note.toJson().toString())
        } catch (_: IOException) {
            // The phone is full. It is still found, unless KetChi is closed before.
        }
    }

    /** Hides one of ours. */
    @Synchronized
    fun hide(post: Post, at: Long, duration: Long, print: String, words: String, voice: VoiceShape?, sound: ByteArray?) {
        val note = SecretNote("", at, duration, print, words.take(SecretNote.MOST_LETTERS), voice)
        val letter = note.toJson()
        if (sound != null) letter.put("sound", Base64.encodeToString(sound, Base64.NO_WRAP))
        val id = post.send(HIDDEN, letter.toString())
        keep(SecretNote(id, at, duration, print, note.words, voice), OURS, sound)
    }

    /** One from the partner has arrived. */
    @Synchronized
    fun receive(letter: Letter) {
        if (!SAFE.matches(letter.id) || theirs.size >= MOST) return
        try {
            val json = JSONObject(letter.text)
            val note = SecretNote.of(letter.id, json)
            val sound = json.optString("sound").takeIf { note.voice != null && it.isNotEmpty() }?.let { Base64.decode(it, Base64.NO_WRAP) }
            if (note.words.isBlank() && sound == null) return
            theirs[note.id] = note
            keep(note, THEIRS, sound)
        } catch (_: JSONException) {
            // From a newer KetChi, perhaps.
        } catch (_: IllegalArgumentException) {
            // Not a sound.
        }
    }

    /** Those between two places of this movie, in order. */
    @Synchronized
    fun between(from: Long, to: Long, duration: Long, print: String?) =
        theirs.values.filter { it.at > from && it.at <= to && it.isIn(duration, print) }.sortedBy(SecretNote::at)

    /** We have found it. From now on it is an ordinary message. */
    @Synchronized
    fun found(post: Post, note: SecretNote) {
        if (theirs.remove(note.id) == null) return
        File(folder, note.id + THEIRS).delete()
        chat.add(ChatLine(note.id, note.words, ours = false, System.currentTimeMillis(), voice = note.voice))
        post.send(FOUND, "", about = note.id)
    }

    /** The partner has found one of ours. */
    @Synchronized
    fun wasFound(id: String): ChatLine? {
        val file = File(folder, id + OURS)
        if (!SAFE.matches(id) || !file.isFile) return null
        val note = read(OURS)[id]
        file.delete()
        return note?.let { ChatLine(id, it.words, ours = true, System.currentTimeMillis(), voice = it.voice) }?.also(chat::add)
    }

    /** They were for, or from, somebody else. */
    @Synchronized
    fun forget() {
        theirs.clear()
        folder.listFiles()?.forEach(File::delete)
    }

    companion object {
        /** The kinds of letters. */
        const val HIDDEN = "secret"
        const val FOUND = "secretFound"

        private const val OURS = ".ours"
        private const val THEIRS = ".theirs"
        private const val MOST = 200

        /** An id becomes the name of a file, so nothing else may be in it. */
        private val SAFE = Regex("[a-z0-9-]{1,40}")
    }
}
