package app.ketchi

import android.content.Context

class Friend(val slot: Int, val name: String)

/**
 * The people who may watch along, besides the partner. Each of them is connected by a link of its own, with its own keys and
 * its own room, see [PhoneLink.ofFriend]. The partner's link knows nothing about them. Which of the two has the movie is
 * decided every time anew.
 */
object Friends {
    /** The same as `MOST_GUESTS` in rust/client. */
    const val MOST = 3

    private fun prefs(context: Context) = context.getSharedPreferences("friends", Context.MODE_PRIVATE)

    fun all(context: Context) = (0 until MOST).filter { PhoneLink.knowsFriend(context, it) }.map { Friend(it, name(context, it)) }

    fun freeSlot(context: Context) = (0 until MOST).firstOrNull { !PhoneLink.knowsFriend(context, it) }

    fun name(context: Context, slot: Int) = prefs(context).getString("name$slot", null) ?: "${slot + 1}"

    fun rename(context: Context, slot: Int, name: String) = prefs(context).edit().putString("name$slot", name.trim().take(30)).apply()

    fun place(context: Context, slot: Int) =
        if (PhoneLink.knowsFriend(context, slot)) PhoneLink.ofFriend(context, slot).state() as? LinkState.Paired else null

    fun forget(context: Context, slot: Int) {
        PhoneLink.ofFriend(context, slot).forgetPartner()
        prefs(context).edit().remove("name$slot").apply()
    }
}
