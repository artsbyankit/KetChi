package app.ketchi.tv

import android.util.Log
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import app.ketchi.Letter
import app.ketchi.LinkState
import app.ketchi.MovieInfo
import app.ketchi.Party
import app.ketchi.PhoneLink
import app.ketchi.PlanResult
import app.ketchi.Post
import app.ketchi.Reach
import app.ketchi.Status
import app.ketchi.Tick
import app.ketchi.updatePlan
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONException
import org.json.JSONObject

/**
 * The real connection to one phone, the same as between two phones. To that phone this TV is either the partner, or its
 * owner's second screen: that depends on where the TV's code was typed. In the second case the phone says so, and may also
 * use this TV like a remote. There is one for as long as KetChi runs. Main thread only.
 */
class Live private constructor(private val context: Context) : Post.Reader {
    /** What happens on the screen because of the phone. */
    interface Listener {
        fun onReaction(reaction: Reaction) {}
        fun onMessage(words: String, ours: Boolean) {}
        fun onCommand(command: JSONObject) {}
        fun onStateChanged() {}

        /** The partner would like a smaller picture, as this one comes too slowly. */
        fun onAskLighter() {}

        /** On a second screen: whether the partner is watching as well, which only the phone knows. */
        fun onTogether(on: Boolean) {}

        /** The partner has probably fallen asleep, and the movie is paused at this place. */
        fun onAsleep(at: Long) {}

        /** Ten times a second while a room is open. */
        fun onTick(tick: Tick) {}

        /** Where our player is, for the phone. */
        fun position() = 0L
        fun isLoading() = false
    }

    val link = PhoneLink.of(context)
    private val post = Post.of(context)
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private val prefs = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE)
    private val clientId = prefs.getString("clientId", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("clientId", it).apply() }

    var listener: Listener? = null
    var state: LinkState = LinkState.Alone
        private set
    /** The room this movie is in: the partner's, or the phone's if that one stands between us. */
    var party: Party? = null
        private set
    private var room = ""

    /** The phone in their hand, while this TV meets the partner itself. */
    private var remote: Party? = null
    private var remoteRoom = ""

    /** The way to the partner that needs no phone in between, see [app.ketchi.Introduction]. */
    private var direct: LinkState.Paired? = null
    val isDirect get() = isSecondScreen && direct != null

    /** A second screen that only knows its phone, and hears from it what the partner does. */
    val followsPhone get() = isSecondScreen && !isDirect
    private var directIsThere = false
    private var running = false

    /** The movie on the screen, as the phone needs to know it. */
    var movie: MovieInfo? = null
    var isWatching = false

    /** What they have chosen, so that it can be kept here while it's watched. */
    var theirs: MovieInfo? = null
        private set

    /** The name of the movie that the partner could send right now. */
    val canSend get() = theirs?.name?.takeIf { (if (isDirect) directIsThere else isPhoneThere) && !followsPhone && !partnerIsWeb }

    /** The phone has KetChi open right now. */
    var isPhoneThere = false
        private set
    var status = Status.CONNECTING
        private set

    val isPaired get() = state is LinkState.Paired
    val reach get() = (state as? LinkState.Paired)?.reach

    /** This TV belongs to the owner of that phone, rather than being the partner's. */
    var isSecondScreen = prefs.getBoolean(SECOND, false)
        private set(value) {
            if (field == value) return
            field = value
            prefs.edit().putBoolean(SECOND, value).apply()
            if (!value) forgetDirect()
        }

    fun start() {
        if (running) return
        running = true
        post.reader = this
        post.start()
        link.wake()
        if (PhoneLink.knowsDirect(context)) PhoneLink.ofDirect(context).wake()
        turn.run()
        tell.run()
    }

    fun stop() {
        running = false
        main.removeCallbacks(turn)
        main.removeCallbacks(tell)
        post.reader = null
        post.stop()
        leave()
        leaveRemote()
    }

    private val turn = object : Runnable {
        override fun run() {
            follow()
            main.postDelayed(this, if (party != null || remote != null) 100 else 300)
        }
    }

    private fun follow() {
        val new = link.state()
        val changed = new != state
        state = new
        val wasDirect = direct
        direct = if (isSecondScreen && PhoneLink.knowsDirect(context)) PhoneLink.ofDirect(context).state() as? LinkState.Paired else null
        if ((wasDirect == null) != (direct == null)) leaveMovie() // from now on this movie is in another room
        val direct = direct
        // For testing: adb shell setprop log.tag.KetChiRoute DEBUG
        if (Log.isLoggable("KetChiRoute", Log.DEBUG) && (new != shownNew || direct != wasDirect)) {
            shownNew = new
            Log.d("KetChiRoute", "phone ${(new as? LinkState.Paired)?.run { "$reach, at home $atHome" }}, partner ${direct?.reach}")
        }
        if (direct != null && new is LinkState.Paired) return followBoth(new, direct)
        leaveRemote()
        if (new !is LinkState.Paired) {
            leave()
            if (new is LinkState.Alone) isSecondScreen = false
        } else if (new.room != room || party == null) {
            leave()
            // As the partner, only while a movie is open. Their phone would otherwise say that we're opening one.
            if (isWatching || isSecondScreen) {
                room = new.room
                party = Party(new.address, new.room, clientId)
            }
        } else if (!isWatching && !isSecondScreen) {
            leave()
        }
        if (changed) listener?.onStateChanged()
        followMovie(party ?: return, fromPhone = isSecondScreen)
    }

    private fun followMovie(party: Party, fromPhone: Boolean) {
        val tick = party.tick(listener?.position() ?: 0, listener?.isLoading() ?: false)
        status = tick.status
        hear(party, fromPhone)
        party.takeMessage()?.let { listener?.onMessage(it, ours = false) }
        listener?.onTick(tick)
    }

    private fun hear(from: Party, fromPhone: Boolean) {
        for (signal in from.takeSignals()) {
            try {
                receive(JSONObject(signal), fromPhone)
            } catch (_: JSONException) {
                // From a newer KetChi, perhaps.
            }
        }
    }

    /** The movie is in the partner's room, and the phone's room is only for the remote. */
    private fun followBoth(phone: LinkState.Paired, partner: LinkState.Paired) {
        val old = shownReach
        shownReach = phone.reach
        if (old != shownReach) listener?.onStateChanged()
        if (phone.room != remoteRoom || remote == null) {
            leaveRemote()
            remoteRoom = phone.room
            remote = Party(phone.address, phone.room, clientId)
        }
        val remote = remote ?: return
        val idle = remote.tick(0, false)
        hear(remote, fromPhone = true)
        if (!isWatching) leave()
        else if (partner.room != room || party == null) {
            leave()
            room = partner.room
            party = Party(partner.address, partner.room, clientId)
        }
        val party = party ?: return listener?.onTick(idle) ?: Unit
        followMovie(party, fromPhone = false)
    }

    private var shownReach: Reach? = null
    private var shownNew: LinkState? = null

    private fun leaveRemote() {
        remote?.leave()
        remote = null
    }

    /** So the next movie begins as a new visit, and the phone sees that this one is over. */
    fun leaveMovie() {
        leave()
        room = ""
    }

    private fun leave() {
        party?.leave()
        party = null
        status = Status.CONNECTING
    }

    /** Only the phone may use this TV like a remote. A partner can't, even if their KetChi was changed. */
    private fun receive(message: JSONObject, fromPhone: Boolean) {
        when (message.getString("type")) {
            "react" -> Reaction.entries.find { it.name == message.getString("what") }?.let {
                listener?.onReaction(it)
                // Without the phone in between, both others hear of it from here.
                if (isDirect) (if (fromPhone) party else remote)?.sendSignal(message.toString())
            }
            "chat" -> hearChat(message, fromPhone)
            // Their internet is too slow for the original. A phone in between passes on what it gets.
            "lighter?" -> if (!fromPhone || !isSecondScreen) listener?.onAskLighter()
            "ring" -> if (!isDirect || !fromPhone) send("end") // a TV has no camera
            "together" -> if (followsPhone && fromPhone) listener?.onTogether(message.optBoolean("on"))
            "asleep" -> listener?.onAsleep(message.optLong("at"))
            "remote" -> if (fromPhone) when (message.optString("do")) {
                "introduce" -> PhoneLink.ofDirect(context) // from now on it says who it is
                "trust" -> PhoneLink.ofDirect(context).trust(message.getString("id"), message.getString("room"), hosts = false)
                "distrust" -> forgetDirect()
                else -> listener?.onCommand(message)
            }
        }
    }

    fun send(type: String, fill: JSONObject.() -> Unit = {}) {
        party?.sendSignal(JSONObject().put("type", type).apply(fill).toString())
    }

    /** What only the phone in their hand needs to know. */
    fun sendPhone(type: String, fill: JSONObject.() -> Unit = {}) {
        (if (isDirect) remote else party)?.sendSignal(JSONObject().put("type", type).apply(fill).toString())
    }

    /** For the phone: whether it is only the remote, and how the partner can recognise this TV. */
    fun describe(json: JSONObject) {
        if (PhoneLink.knowsDirect(context)) json.put("directId", PhoneLink.ofDirect(context).id()).put("direct", isDirect)
    }

    private fun forgetDirect() {
        if (PhoneLink.knowsDirect(context)) PhoneLink.ofDirect(context).forgetPartner()
    }

    fun react(reaction: Reaction) {
        send("react") { put("what", reaction.name) }
        if (isDirect) sendPhone("react") { put("what", reaction.name) }
    }

    private val heard = mutableListOf<String>()

    /** The same message can come from the partner and from our own phone. */
    private fun hearChat(message: JSONObject, fromPhone: Boolean) {
        val id = message.optString("id")
        if (id.isNotEmpty() && id in heard) return
        heard += id
        while (heard.size > 100) heard.removeAt(0)
        listener?.onMessage(message.getString("words"), ours = fromPhone && message.optBoolean("ours"))
    }

    /** A reply from this TV. On a second screen our own phone keeps it in the chat, and sends it on if we don't meet the partner. */
    fun say(words: String) {
        val id = UUID.randomUUID().toString().take(8)
        heard += id
        listener?.onMessage(words, ours = true)
        val fill: JSONObject.() -> Unit = { put("id", id).put("words", words).put("ours", true) }
        when {
            isDirect && party != null -> {
                send("chat", fill)
                sendPhone("chat") { fill().run { put("sent", true) } }
            }
            isSecondScreen -> sendPhone("chat", fill)
            else -> post.send(Letter.SAY, words)
        }
    }

    override fun onLetter(letter: Letter) {
        when (letter.kind) {
            Letter.SAY -> listener?.onMessage(letter.text, ours = false)
            SECOND -> isSecondScreen = letter.text == "on"
        }
    }

    override fun onDelivered() {}

    /** Lets the phone watch the movie that is only on this TV. */
    fun offer(movie: Movie): Boolean {
        val party = party ?: return false
        return try {
            val file = context.contentResolver.openFileDescriptor(movie.uri ?: return false, "r") ?: return false
            val size = file.statSize
            if (size <= 0) return file.close().let { false }
            party.offerMovie(file.detachFd(), size)
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** A browser can't send its movie. */
    var partnerIsWeb = false
        private set

    fun forget() {
        isSecondScreen = false
        forgetDirect()
        partnerIsWeb = false
        isPhoneThere = false
        post.forget()
        link.forgetPartner()
    }

    /** The phone's first screen shows whether we're here, and whether we are waiting in a movie. */
    private val tell = object : Runnable {
        override fun run() {
            val now = state as? LinkState.Paired
            val (movie, watching) = movie to isWatching
            val partner = direct
            background.execute {
                val plan = if (now == null || now.reach == Reach.OFFLINE) null
                else (updatePlan(now.address, now.room, clientId, movie, null, watching && partner == null) as? PlanResult.Known)?.plan
                val theirPlan = if (partner == null || partner.reach == Reach.OFFLINE) null
                else (updatePlan(partner.address, partner.room, clientId, movie, null, watching) as? PlanResult.Known)?.plan
                main.post {
                    directIsThere = theirPlan?.online == true
                    val could = canSend
                    if (partner != null) theirs = theirPlan?.partnerMovie ?: theirs
                    else if (plan != null) theirs = plan.partnerMovie
                    if (plan?.online == true) partnerIsWeb = plan.partnerIsWeb
                    val there = plan?.online == true
                    val changed = there != isPhoneThere
                    isPhoneThere = there
                    if (changed || could != canSend) listener?.onStateChanged()
                }
            }
            main.postDelayed(this, TELL_MS)
        }
    }

    companion object {
        /** A letter with "on" from the phone whose second screen this is. The same word is in the phone app. */
        const val SECOND = "secondScreen"
        private const val TELL_MS = 2_000L

        @Volatile
        private var only: Live? = null

        fun of(context: Context) = only ?: Live(context.applicationContext).also { only = it }
    }
}
