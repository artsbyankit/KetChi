package app.ketchi

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/**
 * Lets somebody's own TV connect with their partner directly, so the phone may be off. The phone introduces the two:
 * it passes on which device the TV is and which the partner's, over connections that are encrypted already. The partner
 * says yes once. Their KetChi then lets in exactly that TV, on a link of its own, and forgets it together with the partner.
 *
 * Everything here is kept, as a letter may arrive while KetChi is closed.
 */
object Introduction {
    /** The kinds of letters. The text is the TV's id, except for [YES]. */
    private const val ASK = "tvAsk"
    private const val YES = "tvYes"
    private const val NO = "tvNo"
    private const val GONE = "tvGone"

    private const val ASKED = "tvAsked"
    private const val ANSWER = "tvAnswer"
    private const val GUEST = "tvGuest"
    private const val OFFERED = "tvOffered"

    private fun prefs(context: Context) = context.getSharedPreferences("introduction", Context.MODE_PRIVATE)

    /** Returns whether the letter was one of ours. */
    fun receive(context: Context, letter: Letter): Boolean {
        val prefs = prefs(context)
        val asked = prefs.getString(ASKED, null)
        when (letter.kind) {
            ASK -> if (letter.text.length in 1..100) prefs.edit().putString(GUEST, letter.text).apply()
            YES -> try {
                val answer = JSONObject(letter.text)
                // Only the answer to our own question, for the TV it was about.
                if (asked != null && answer.getString("for") == asked) {
                    prefs.edit().putString(ANSWER, JSONObject().put("id", answer.getString("id")).put("room", answer.getString("room")).toString()).apply()
                }
            } catch (_: JSONException) {
                // From a newer KetChi, perhaps.
            }
            NO -> if (letter.text == asked) prefs.edit().remove(ASKED).apply()
            GONE -> {
                prefs.edit().remove(GUEST).apply()
                forgetDirect(context)
            }
            else -> return false
        }
        return true
    }

    // ---- With the TV in our room ----

    fun ask(context: Context, tv: String) {
        prefs(context).edit().putString(ASKED, tv).putBoolean(OFFERED, true).remove(ANSWER).apply()
        Post.of(context).send(ASK, tv)
    }

    /** Asked at least once for this TV. After a no, only the user asks again. */
    fun wasOffered(context: Context) = prefs(context).run { getBoolean(OFFERED, false) || contains(ASKED) }

    /** We wait for the partner's yes. */
    fun isAsked(context: Context) = prefs(context).run { contains(ASKED) && !contains(ANSWER) }

    /** What the TV has to know, once the partner has said yes. */
    fun answer(context: Context): JSONObject? = prefs(context).getString(ANSWER, null)?.let(::JSONObject)

    /** Our TV is no longer ours. */
    fun takeBack(context: Context) {
        val tv = prefs(context).getString(ASKED, null)
        prefs(context).edit().remove(ASKED).remove(ANSWER).remove(OFFERED).apply()
        if (tv == null) return
        Post.of(context).send(GONE, tv)
    }

    // ---- At the partner's ----

    /** Our partner's TV would like to come in. */
    fun guest(context: Context): String? = prefs(context).getString(GUEST, null)

    fun reply(context: Context, tv: String, yes: Boolean, newRoom: () -> String) {
        prefs(context).edit().remove(GUEST).apply()
        if (yes) {
            val link = PhoneLink.ofDirect(context)
            val room = newRoom()
            if (link.trust(tv, room, hosts = true)) {
                Post.of(context).send(YES, JSONObject().put("for", tv).put("id", link.id()).put("room", room).toString())
                return
            }
        }
        Post.of(context).send(NO, tv)
    }

    /** Another partner, or none. Nobody they have introduced stays. */
    fun forget(context: Context) {
        prefs(context).edit().clear().apply()
        forgetDirect(context)
    }

    private fun forgetDirect(context: Context) {
        if (PhoneLink.knowsDirect(context)) PhoneLink.ofDirect(context).forgetPartner()
    }
}
