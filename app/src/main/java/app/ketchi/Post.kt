package app.ketchi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Something for the partner. [about] is another message, for example the one that gets a heart. */
class Letter(val id: String, val kind: String, val text: String, val about: String = "") {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("text", text).put("about", about)

    companion object {
        const val SAY = "say"
        const val LOVE = "love"

        /** The text is the sound, and [about] its [VoiceShape]. */
        const val VOICE = "voice"

        /** A movie for the [NextList], under this letter's id. */
        const val NEXT = "next"

        /** [about] is off the list, watched or not. */
        const val NEXT_DONE = "nextDone"

        fun fromJson(json: JSONObject) =
            Letter(json.getString("id"), json.getString("kind"), json.optString("text"), json.optString("about"))
    }
}

/**
 * Brings every letter to the partner once and in order, whenever both have KetChi open, with or without a movie.
 * Each stays in a file here until the partner's phone confirms it. There is one for as long as the app runs.
 */
class Post private constructor(private val context: Context) {
    /** All of it is called on the main thread. */
    interface Reader {
        /** Something new, already kept in the [Chat] if it belongs there. */
        fun onLetter(letter: Letter)

        /** Everything we wrote has arrived. */
        fun onDelivered()
    }

    /** The screen. Without one, KetChi is closed, and [onUnread] tells the viewer instead. */
    var reader: Reader? = null
    var onUnread = { _: Letter -> }

    val chat = Chat(context)
    val next = NextList(context)
    val secrets = SecretNotes(context, chat)
    private val main = Handler(Looper.getMainLooper())
    private val link = PhoneLink.of(context)
    private val prefs = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE)
    private val kept = context.getSharedPreferences("post", Context.MODE_PRIVATE)
    private val folder = File(context.filesDir, "post").apply(File::mkdirs)
    private val lock = Object()

    private val waiting: MutableList<Pair<File, Letter>> = folder.listFiles().orEmpty().sortedBy(File::getName)
        .mapNotNull { file ->
            try {
                file to Letter.fromJson(JSONObject(file.readText()))
            } catch (_: JSONException) {
                file.delete() // cut off when the phone lost power
                null
            } catch (_: IOException) {
                null
            }
        }.toMutableList()

    /** What has arrived, as the partner sends a letter again when our receipt got lost. */
    private val known = kept.getString("known", "").orEmpty().split(' ').filter(String::isNotEmpty).toMutableList()
    private val receipts = mutableListOf<String>()
    private var sentAt = 0L
    private var greetedAt = 0L

    /** Their KetChi knows letters. Before 0.1.5 it didn't. */
    private var partnerKnows = kept.getString("confirms", null) != null

    @Volatile
    private var turn = 0 // of the threads; an older turn ends

    /** Something hasn't reached the partner, and won't in the next moment. */
    val isWaiting: Boolean
        get() = synchronized(lock) { waiting.isNotEmpty() && (place() == null || sentAt > 0 && now() - sentAt > SOON_MS) }

    fun start() {
        val ours = synchronized(lock) { ++turn }
        thread(name = "post out") { while (turn == ours) sendNext() }
        thread(name = "post in") { receive(ours) }
    }

    fun stop() = synchronized(lock) {
        turn++
        lock.notifyAll()
    }

    /** Returns its id. */
    fun send(kind: String, text: String, about: String = ""): String {
        val letter = Letter(UUID.randomUUID().toString().take(8), kind, text, about)
        val file = File(folder, "%013d-%s".format(System.currentTimeMillis(), letter.id))
        try {
            file.writeText(letter.toJson().toString())
        } catch (_: IOException) {
            // The phone is full. It still goes out, unless KetChi is closed before.
        }
        synchronized(lock) {
            waiting += file to letter
            lock.notifyAll()
        }
        return letter.id
    }

    /** For a new partner: these were meant for someone else. */
    fun forget() = synchronized(lock) {
        waiting.forEach { (file, _) -> file.delete() }
        waiting.clear()
        receipts.clear()
        partnerKnows = false
        kept.edit().remove("confirms").apply()
    }

    /** What an older KetChi can still get, while both are in a movie. Null when there is nothing. */
    fun takeForOldPartner(): String? {
        synchronized(lock) {
            if (partnerKnows) return null
            while (waiting.isNotEmpty()) {
                val (file, letter) = waiting.removeAt(0)
                file.delete()
                if (letter.kind == Letter.SAY) return letter.text
            }
        }
        return null
    }

    private class Place(val address: String, val room: String, val clientId: String)

    /** Where letters go right now, or null while the partner can't be reached. */
    private fun place(): Place? {
        val state = link.state() as? LinkState.Paired ?: return null
        if (state.reach == Reach.OFFLINE) return null
        return Place(state.address, state.room, prefs.getString("clientId", null) ?: return null)
    }

    private fun sendNext() {
        val place = place()
        val text = synchronized(lock) {
            val next = if (place == null) null else nextToSend()
            if (next == null) lock.wait(400)
            next
        } ?: return
        val sent = Native.sendMail((place ?: return).address, place.room, place.clientId, text)
        if (sent != 0) Thread.sleep(if (sent == 2) 5_000 else 1_000)
    }

    /** Receipts first, then the oldest letter. One at a time, so they arrive in order. */
    private fun nextToSend(): String? {
        if (receipts.isNotEmpty()) return JSONObject().put("got", receipts.removeAt(0)).toString()
        if (!partnerKnows && now() - greetedAt > GREET_AGAIN_MS) {
            greetedAt = now()
            return JSONObject().put("hello", 1).toString()
        }
        val (_, letter) = waiting.firstOrNull() ?: return null
        if (!partnerKnows || sentAt > 0 && now() - sentAt < AGAIN_MS) return null
        sentAt = now()
        return letter.toJson().toString()
    }

    private fun receive(ours: Int) {
        var after = 0L
        var room = ""
        while (turn == ours) {
            val place = place()
            if (place == null) {
                Thread.sleep(400)
                continue
            }
            if (place.room != room) after = 0
            room = place.room
            val answer = Native.receiveMail(place.address, place.room, place.clientId, after)
            if (answer == null || answer == "old") {
                Thread.sleep(if (answer == null) 1_000 else 5_000)
                continue
            }
            val letters = JSONArray(answer)
            for (index in 0 until letters.length()) {
                val mail = letters.getJSONObject(index)
                after = maxOf(after, mail.getLong("id"))
                try {
                    open(JSONObject(mail.getString("text")))
                } catch (_: JSONException) {
                    // From a newer KetChi, perhaps.
                }
            }
        }
    }

    private fun open(json: JSONObject) {
        val greeted = json.has("hello")
        synchronized(lock) {
            if (!partnerKnows) {
                partnerKnows = true
                kept.edit().putString("confirms", "yes").apply()
            }
            if (greeted) receipts += "hello"
            lock.notifyAll()
        }
        if (greeted) return
        if (json.has("got")) return delivered(json.getString("got"))

        val letter = Letter.fromJson(json)
        synchronized(lock) {
            receipts += letter.id
            lock.notifyAll()
            if (letter.id in known) return
            known += letter.id
            while (known.size > MOST_KNOWN) known.removeAt(0)
            kept.edit().putString("known", known.joinToString(" ")).apply()
        }
        when (letter.kind) {
            Letter.SAY -> chat.add(ChatLine(letter.id, letter.text, ours = false, System.currentTimeMillis()))
            Letter.VOICE -> keepVoice(letter)
            Letter.NEXT -> next.add(NextMovie(letter.id, letter.text, ours = false))
            Letter.NEXT_DONE -> next.remove(letter.about)
            Letter.LOVE -> chat.love(letter.about, letter.text == "on")
        }
        if (Introduction.receive(context, letter) || Ahead.receive(context, letter)) return
        if (letter.kind == SecretNotes.HIDDEN) return secrets.receive(letter) // and not a word about it
        main.post { reader?.onLetter(letter) ?: onUnread(letter) }
    }

    private fun keepVoice(letter: Letter) {
        val shape = VoiceShape.of(letter.about) ?: return
        try {
            chat.voiceFile(letter.id).writeBytes(Base64.decode(letter.text, Base64.NO_WRAP))
            chat.add(ChatLine(letter.id, "", ours = false, System.currentTimeMillis(), voice = shape))
        } catch (_: IOException) {
            // The phone is full.
        } catch (_: IllegalArgumentException) {
            // Not a sound.
        }
    }

    private fun delivered(id: String) {
        val all = synchronized(lock) {
            val (file, letter) = waiting.firstOrNull() ?: return
            if (letter.id != id) return
            waiting.removeAt(0)
            file.delete()
            sentAt = 0
            lock.notifyAll()
            waiting.isEmpty()
        }
        if (all) main.post { reader?.onDelivered() }
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        private const val MOST_KNOWN = 300
        private const val AGAIN_MS = 6_000L
        private const val GREET_AGAIN_MS = 5_000L
        private const val SOON_MS = 3_000L

        @Volatile
        private var only: Post? = null

        fun of(context: Context): Post = only ?: synchronized(this) {
            only ?: Post(context.applicationContext).also { only = it }
        }
    }
}
