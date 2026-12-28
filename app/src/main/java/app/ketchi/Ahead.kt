package app.ketchi

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/**
 * Sending a movie to the partner before movie night, for example overnight. This is what the two have agreed on, kept in case
 * a phone restarts. AheadService does the work.
 */
object Ahead {
    /** The kinds of letters. */
    private const val OFFER = "ahead"
    private const val YES = "aheadYes"
    private const val NO = "aheadNo"
    private const val STOP = "aheadStop"
    private const val GOT = "aheadGot"

    private const val SENDING = "sending"
    private const val OFFERED = "offered"
    private const val TAKING = "taking"
    private const val NEWS = "news"

    /** One of ours on its way. [small] is a smaller copy, which has to be made first; then [ready] is the file. */
    class Sending(val id: String, val movie: String, val name: String, val small: Boolean, val ready: String?, val agreed: Boolean)

    /** One of theirs. [size] is only about right before it begins. */
    class Coming(val id: String, val name: String, val size: Long)

    /** Something to tell the viewer once. */
    enum class News { REFUSED, STOPPED, ARRIVED_THERE, ARRIVED_HERE, NO_ROOM, CANT_MAKE_SMALL }

    private fun prefs(context: Context) = context.getSharedPreferences("ahead", Context.MODE_PRIVATE)

    private fun read(context: Context, what: String) = try {
        prefs(context).getString(what, null)?.let(::JSONObject)
    } catch (_: JSONException) {
        null
    }

    private fun keep(context: Context, what: String, json: JSONObject?) = prefs(context).edit().putString(what, json?.toString()).apply()

    fun sending(context: Context) = read(context, SENDING)?.run {
        Sending(getString("id"), getString("movie"), getString("name"), getBoolean("small"), optString("ready").ifEmpty { null }, getBoolean("agreed"))
    }

    private fun coming(json: JSONObject?) = json?.run { Coming(getString("id"), getString("name"), getLong("size")) }

    /** They would like to send one, and we haven't answered. */
    fun offered(context: Context) = coming(read(context, OFFERED))
    fun taking(context: Context) = coming(read(context, TAKING))

    /** Whether there is anything to do for this phone. */
    fun isWanted(context: Context) = sending(context)?.let { it.agreed || it.small && it.ready == null } == true || taking(context) != null

    fun offer(context: Context, movie: String, name: String, size: Long, small: Boolean) {
        val id = Post.of(context).send(OFFER, JSONObject().put("name", name).put("size", size).toString())
        keep(context, SENDING, JSONObject().put("id", id).put("movie", movie).put("name", name).put("small", small).put("agreed", false))
    }

    fun ready(context: Context, file: String) = read(context, SENDING)?.let { keep(context, SENDING, it.put("ready", file)) }

    fun answer(context: Context, yes: Boolean) {
        val offer = read(context, OFFERED) ?: return
        keep(context, OFFERED, null)
        if (yes) keep(context, TAKING, offer)
        Post.of(context).send(if (yes) YES else NO, "", about = offer.getString("id"))
    }

    /** Neither of them goes on with it. What has arrived stays hidden, and Android deletes it after a week. */
    fun stop(context: Context) {
        val id = sending(context)?.id ?: taking(context)?.id ?: return
        forget(context)
        Post.of(context).send(STOP, "", about = id)
    }

    fun arrived(context: Context) {
        val id = taking(context)?.id ?: return
        keep(context, TAKING, null)
        tell(context, News.ARRIVED_HERE)
        Post.of(context).send(GOT, "", about = id)
    }

    /** They have all of it. */
    fun delivered(context: Context) {
        if (sending(context) == null) return
        keep(context, SENDING, null)
        tell(context, News.ARRIVED_THERE)
    }

    /** It can't go on here. */
    fun giveUp(context: Context, why: News) {
        stop(context)
        tell(context, why)
    }

    fun forget(context: Context) = prefs(context).edit().remove(SENDING).remove(OFFERED).remove(TAKING).apply()

    private fun tell(context: Context, news: News) = prefs(context).edit().putString(NEWS, news.name).apply()

    fun takeNews(context: Context): News? {
        val news = prefs(context).getString(NEWS, null) ?: return null
        prefs(context).edit().remove(NEWS).apply()
        return News.entries.find { it.name == news }
    }

    /** Returns whether the letter was one of ours. */
    fun receive(context: Context, letter: Letter): Boolean {
        val sending = sending(context)
        when (letter.kind) {
            OFFER -> try {
                val json = JSONObject(letter.text)
                val name = json.getString("name").take(200)
                if (name.isNotBlank()) keep(context, OFFERED, JSONObject().put("id", letter.id).put("name", name).put("size", json.getLong("size")))
            } catch (_: JSONException) {
                // From a newer KetChi, perhaps.
            }
            YES -> if (sending?.id == letter.about) read(context, SENDING)?.let { keep(context, SENDING, it.put("agreed", true)) }
            NO -> if (sending?.id == letter.about) {
                keep(context, SENDING, null)
                tell(context, News.REFUSED)
            }
            GOT -> if (sending?.id == letter.about) delivered(context)
            STOP -> if (letter.about in setOf(sending?.id, taking(context)?.id, offered(context)?.id)) {
                val began = sending != null || taking(context) != null
                forget(context)
                if (began) tell(context, News.STOPPED)
            }
            else -> return false
        }
        return true
    }

    /** A room of its own, so it's never in the way when the two of them watch something meanwhile. */
    fun roomFor(room: String): String {
        val turned = room.reversed()
        return if (turned != room) turned else turned.dropLast(1) + if (turned.last() == 'A') 'B' else 'A'
    }
}
