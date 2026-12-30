package app.ketchi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import org.json.JSONObject

/** Where the two phones are with each other. The names match `State` in rust/link. */
sealed interface LinkState {
    data object Alone : LinkState
    data class Inviting(val code: String) : LinkState
    data class Asked(val pictures: String) : LinkState
    data object Looking : LinkState
    data class AwaitingYes(val pictures: String) : LinkState
    data class Failed(val reason: String) : LinkState

    /** [address] is on this phone; everything sent there goes to the partner, encrypted. */
    data class Paired(val reach: Reach, val address: String, val room: String, val atHome: Boolean = false) : LinkState

    val isPairing get() = this is Inviting || this is Asked || this is Looking || this is AwaitingYes || this is Failed
}

enum class Reach { OFFLINE, HELPER, DIRECT }

/**
 * The direct, encrypted connection between the two phones. The pairing is a file in KetChi's own
 * storage, so updates and restarts keep it. There is one for as long as the app runs.
 */
class PhoneLink private constructor(context: Context, folder: File) {
    private val handle = Native.startLink(context, folder.path)

    init {
        val network = context.getSystemService(ConnectivityManager::class.java)
        if (handle != 0L) {
            network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                private var last: Network? = null
                override fun onCapabilitiesChanged(now: Network, abilities: NetworkCapabilities) {
                    if (now != last) act(NETWORK_CHANGED)
                    last = now
                }
            })
        }
    }

    fun state(): LinkState {
        val json = JSONObject((if (handle == 0L) null else Native.linkState(handle)) ?: return LinkState.Alone)
        return when (json.getString("state")) {
            "inviting" -> LinkState.Inviting(json.getString("code"))
            "asked" -> LinkState.Asked(json.getString("pictures"))
            "looking" -> LinkState.Looking
            "awaitingYes" -> LinkState.AwaitingYes(json.getString("pictures"))
            "failed" -> LinkState.Failed(json.getString("reason"))
            "paired" -> LinkState.Paired(
                Reach.valueOf(json.getString("reach").uppercase()), json.getString("address"), json.getString("room"), json.optBoolean("home"),
            )
            else -> LinkState.Alone
        }
    }

    fun invite() = act(INVITE)
    /** Shows a different code; the old one no longer works. */
    fun newCode() = act(NEW_CODE)
    fun join(code: String) = act(JOIN, code)
    fun answer(yes: Boolean) = act(if (yes) YES else NO)
    fun cancel() = act(CANCEL)
    fun forgetPartner() = act(FORGET)

    /** Android may have put KetChi to sleep while another app was in front. Reach out again at once. */
    fun wake() = act(NETWORK_CHANGED)

    /** What the other devices know this one by. */
    fun id(): String = (if (handle == 0L) null else Native.linkId(handle)).orEmpty()

    /** Connects without a code, see [Introduction]. Exactly one of the two [hosts]. */
    fun trust(id: String, room: String, hosts: Boolean) = handle != 0L && Native.linkTrust(handle, id, room, hosts)

    private fun act(what: Int, code: String = "") {
        if (handle != 0L) Native.linkDo(handle, what, code)
    }

    companion object {
        private const val INVITE = 0
        private const val JOIN = 1
        private const val YES = 2
        private const val NO = 3
        private const val CANCEL = 4
        private const val FORGET = 5
        private const val NETWORK_CHANGED = 6
        private const val NEW_CODE = 7

        @Volatile
        private var only: PhoneLink? = null

        fun of(context: Context): PhoneLink = only ?: synchronized(this) {
            only ?: PhoneLink(context.applicationContext, context.filesDir).also { only = it }
        }

        @Volatile
        private var tv: PhoneLink? = null

        /** To our own TV. It has its own file, so a TV can never take the partner's place. */
        fun ofTv(context: Context): PhoneLink = tv ?: synchronized(this) {
            tv ?: PhoneLink(context.applicationContext, File(context.filesDir, "tv").apply(File::mkdirs)).also { tv = it }
        }

        @Volatile
        private var direct: PhoneLink? = null

        /** Between somebody's own TV and their partner's phone, see [Introduction]. Both of them call it this. */
        fun ofDirect(context: Context): PhoneLink = direct ?: synchronized(this) {
            direct ?: PhoneLink(context.applicationContext, File(context.filesDir, "direct").apply(File::mkdirs)).also { direct = it }
        }

        private val friends = mutableMapOf<Int, PhoneLink>()

        /** To a friend, see [Friends]. Every one of them has a file of its own, so none can take the partner's place. */
        fun ofFriend(context: Context, slot: Int): PhoneLink = synchronized(this) {
            friends.getOrPut(slot) { PhoneLink(context.applicationContext, File(context.filesDir, "friends/$slot").apply(File::mkdirs)) }
        }

        fun knowsFriend(context: Context, slot: Int) = isPaired(File(context.filesDir, "friends/$slot/link.json"))

        fun wakeFriends() = synchronized(this) { friends.values.forEach(PhoneLink::wake) }

        fun knowsDirect(context: Context) = File(context.filesDir, "direct/link.json").exists()

        /** Whether there ever was a TV. Without one, nothing has to run for it. */
        fun knowsTv(context: Context) = tv != null || isPaired(File(context.filesDir, "tv/link.json"))

        /** Up to 0.1.9 every phone got such a file, also without a TV. */
        private fun isPaired(file: File) = try {
            !JSONObject(file.readText()).isNull("partner")
        } catch (_: java.io.IOException) {
            false
        } catch (_: org.json.JSONException) {
            false
        }
    }
}
