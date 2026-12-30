package app.ketchi

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The friends who watch our movie, while this phone has it open. All rules about who follows whom are in rust/client/src/circle.rs.
 * The partner isn't in here: their room stays exactly as it is for two. Main thread only.
 */
class Group(private val context: Context, private val clientId: String, private val friends: List<Friend>) {
    private var handle = Native.circle(clientId)
    private var opened = false
    private var here = emptySet<Int>()
    private var seatedAt = -SEAT_AGAIN_MS

    /** Somebody besides the partner is watching. */
    val hasCompany get() = here.isNotEmpty()

    /** A guest has paused, resumed or jumped. */
    var onOrder = { _: Boolean, _: Long -> }
    var onHere = { _: Friend, _: Boolean -> }
    var onReaction = { _: Reaction -> }

    /** Who, an ID and the words. The other guests have them already. */
    var onChat = { _: String, _: String, _: String -> }

    /** Call it with every tick, after the player has done what the partner's room wants. */
    fun follow(playing: Boolean, position: Long, buffering: Boolean, duration: Long) {
        if (handle == 0L) return
        val now = SystemClock.elapsedRealtime()
        if (now - seatedAt > SEAT_AGAIN_MS) {
            seatedAt = now
            // A link gets another address when it starts anew.
            for (friend in friends) Friends.place(context, friend.slot)?.let {
                Native.seat(handle, friend.slot.toLong(), friend.name, it.address, it.room)
            }
        }
        if (!opened && duration > 0) {
            opened = true
            Native.openedInCircle(handle, duration, position)
        }
        val answer = Native.tickCircle(handle, playing, position, buffering)
        val present = answer.drop(2).chunked(2).filter { (_, presence) -> presence == HERE }.map { (slot) -> slot.toInt() }.toSet()
        val before = here
        here = present
        for (friend in friends) if ((friend.slot in before) != (friend.slot in present)) onHere(friend, friend.slot in present)
        val signals = Native.takeFromCircle(handle)
        if (signals != null) JSONArray(signals).let { list ->
            for (at in 0 until list.length()) try {
                receive(list.getJSONArray(at).getLong(0), JSONObject(list.getJSONArray(at).getString(1)))
            } catch (_: JSONException) {
                // From a newer KetChi, perhaps.
            }
        }
        if (answer[0] >= 0) onOrder(answer[0] == 1L, answer[1])
    }

    private fun receive(slot: Long, message: JSONObject) {
        when (message.getString("type")) {
            "react" -> Reaction.entries.find { it.name == message.getString("what") }?.let(onReaction)
            "chat" -> onChat(message.getString("from"), message.optString("id"), message.getString("words").take(MOST_WORDS))
            // This phone makes one smaller copy at most, and that one is for the partner.
            "lighter?" -> answer(slot, JSONObject().put("type", "lighter").put("parts", 0).put("cannot", true))
            "ring" -> answer(slot, JSONObject().put("type", "end"))
        }
    }

    private fun answer(slot: Long, message: JSONObject) = Native.sendToCircle(handle, slot, message.toString())

    private fun sendAll(message: JSONObject) {
        if (handle != 0L) Native.sendToCircle(handle, -1, message.toString())
    }

    fun react(reaction: Reaction) = sendAll(JSONObject().put("type", "react").put("what", reaction.name))

    /** Without [from] it is from us. */
    fun say(id: String, words: String, from: String? = null) =
        sendAll(JSONObject().put("type", "chat").put("id", id).put("words", words).apply { if (from != null) put("from", from) })

    fun offerMovie(file: ParcelFileDescriptor) {
        val size = file.statSize
        if (handle == 0L || size <= 0) return file.close()
        Native.offerToCircle(handle, file.detachFd(), size)
    }

    fun shareSubtitles(extension: String, content: ByteArray) {
        if (handle != 0L) Native.shareSubtitlesInCircle(handle, extension, content)
    }

    fun leave() {
        if (handle != 0L) Native.leaveCircle(handle)
        handle = 0
        here = emptySet()
    }

    companion object {
        private const val HERE = 2L
        private const val SEAT_AGAIN_MS = 2_000L
        private const val MOST_WORDS = 2_000

        /** Lets friends see on their first screen what we watch, and that they can hop in. */
        fun tell(context: Context, clientId: String, friends: List<Friend>, movie: MovieInfo?, watching: Boolean) {
            val places = friends.mapNotNull { Friends.place(context, it.slot) }.filter { it.reach != Reach.OFFLINE }
            // One after the other would keep the last one waiting for a slow first one.
            for (place in places) thread { updatePlan(place.address, place.room, clientId, movie, null, watching) }
        }
    }
}
