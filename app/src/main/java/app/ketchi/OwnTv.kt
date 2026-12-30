package app.ketchi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.concurrent.thread
import kotlin.math.abs
import org.json.JSONException
import org.json.JSONObject

/** What the TV last told us about itself. */
class TvState(
    val movie: String?, val duration: Long, val position: Long, val playing: Boolean, val loading: Boolean,
    val volume: Int, val loudest: Int, val info: MovieInfo?,
    /** They went on where they had stopped another time. */
    val hopsBack: Boolean = false,
    /** It is connected with the partner itself, so this phone is only its remote. */
    val direct: Boolean = false,
    /** What the partner has to know to let it in, once it was asked for that. */
    val directId: String? = null,
    val together: Boolean = false,
)

class TvMovie(val index: Int, val title: String, val duration: Long)

/**
 * Our own TV, as a second screen. We are like a remote for it. While it plays, this phone also stands between it and
 * the partner: what one of them does, the other one sees. For the partner nothing is different from watching with us on
 * the phone. There is one for as long as the app runs. Main thread only.
 */
class OwnTv private constructor(private val context: Context) {
    /** Only once it is needed. Most phones have no TV, and then nothing has to run for one. */
    val link by lazy { PhoneLink.ofTv(context) }
    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE)
    private val clientId get() = prefs.getString("clientId", null)

    var onChange = {}
    var onReaction = { _: Reaction -> }
    var state: TvState? = null
        private set
    var movies: List<TvMovie> = emptyList()
        private set

    private var tv: Party? = null
    private var room = ""
    private var told = 0L
    private var heardAt = 0L

    /** The TV has KetChi open and answers. */
    val isThere get() = tv != null && heardAt > 0 && SystemClock.elapsedRealtime() - heardAt < SILENT_MS

    // ---- The partner's side, only while the TV has a movie open ----

    private var couple: Party? = null
    private var coupleRoom = ""
    private var coupleTold = false
    private var follows = false
    private var together = false

    /** What the TV knows about that. Null when it has begun another movie or visit. */
    private var toldTogether: Boolean? = null

    /** The movie takes a detour over this phone, which is in another network than the TV. */
    val isDetour: Boolean
        get() {
            val now = link.state() as? LinkState.Paired ?: return false
            return hasMovie && together && now.reach != Reach.OFFLINE && !now.atHome
        }

    val isTogether get() = if (state?.direct == true) state?.together == true else together

    /** The TV has a movie open, and this phone has to stay between it and the partner. */
    val hasMovie get() = opened > 0 && !isGone

    /** Where the movie is, as nothing plays on this phone. */
    private var playing = false
    private var place = 0L
    private var placeAt = 0L
    private var opened = 0L
    private var openedMovie: String? = null
    private var tvWants: Boolean? = null
    private var partnerWants: Boolean? = null
    private var running = false

    /** The phone itself is in a movie, and has the partner's room for itself. */
    var phoneIsWatching = false
        set(value) {
            if (value == field) return
            field = value
            // Both would be the same person to the partner's room, so one has to be gone before the other comes.
            if (value) leavePartner() else phoneLeftAt = SystemClock.elapsedRealtime()
        }
    private var phoneLeftAt = 0L
    private val pin = SamePin()

    /** Turned off, or without a network. A short silence is nothing. */
    private val isGone get() = heardAt > 0 && SystemClock.elapsedRealtime() - heardAt > GONE_MS

    fun start() {
        if (running) return
        running = true
        link.wake()
        turn.run()
    }

    fun stop() {
        running = false
        main.removeCallbacks(turn)
        leavePartner()
        leaveTv()
    }

    fun forget() {
        Introduction.takeBack(context)
        tell("off")
        main.postDelayed({
            leavePartner()
            leaveTv()
            link.forgetPartner()
            onChange()
        }, 600)
    }

    private val turn = object : Runnable {
        override fun run() {
            follow()
            main.postDelayed(this, if (tv != null) 100 else 400)
        }
    }

    private fun follow() {
        val id = clientId ?: return
        val now = link.state() as? LinkState.Paired
        if (now == null) {
            if (tv != null) leaveTv()
            return
        }
        if (now.room != room || tv == null) {
            leaveTv()
            room = now.room
            tv = Party(now.address, now.room, id)
        }
        val tv = tv ?: return
        val time = SystemClock.elapsedRealtime()
        if (now.reach != Reach.OFFLINE && !isThere && time - told > TELL_AGAIN_MS) {
            told = time
            tell("on")
        }
        val tick = tv.tick(where(), false)
        for (signal in tv.takeSignals()) {
            try {
                receive(JSONObject(signal))
            } catch (_: JSONException) {
                // From a newer KetChi, perhaps.
            }
        }
        if (isGone && state != null) closeMovie(tv)
        followMovie(tv, tick)
        followPartner(tv, id, tick)
        // The TV can't see the partner itself.
        if (isThere && opened > 0 && toldTogether != together) {
            toldTogether = together
            tv.sendSignal(JSONObject().put("type", "together").put("on", together).toString())
        }
    }

    private fun leaveTv() {
        val was = tv != null
        tv?.leave()
        tv = null
        state = null
        heardAt = 0
        opened = 0
        tvWants = null
        toldTogether = null
        pin.forget()
        if (was) onChange()
    }

    /** Says that it is ours. Until then it would take us for its partner. */
    private fun tell(words: String) {
        val now = link.state() as? LinkState.Paired ?: return
        val id = clientId ?: return
        val letter = Letter("tv" + SystemClock.elapsedRealtime().toString(36), SECOND, words)
        thread { Native.sendMail(now.address, now.room, id, letter.toJson().toString()) }
    }

    private fun receive(message: JSONObject) {
        when (message.getString("type")) {
            "tv" -> {
                heardAt = SystemClock.elapsedRealtime()
                state = TvState(
                    movie = message.optString("movie").ifEmpty { null },
                    duration = message.optLong("duration"),
                    position = message.optLong("position"),
                    playing = message.optBoolean("playing"),
                    loading = message.optBoolean("loading"),
                    volume = message.optInt("volume"),
                    loudest = message.optInt("loudest", 1),
                    info = message.optJSONObject("info")?.let(MovieInfo::fromJson),
                    hopsBack = message.optBoolean("hopsBack"),
                    direct = message.optBoolean("direct"),
                    directId = message.optString("directId").ifEmpty { null },
                    together = message.optBoolean("together"),
                )
                introduce()
                onChange()
            }
            "movies" -> {
                val list = message.getJSONArray("list")
                val new = List(list.length()) { at ->
                    val one = list.getJSONObject(at)
                    TvMovie(one.getInt("index"), one.getString("title"), one.optLong("duration"))
                }
                movies = if (message.optInt("from") == 0) new else movies + new
                onChange()
            }
            "react" -> Reaction.entries.find { it.name == message.getString("what") }?.let {
                couple?.sendSignal(message.toString())
                onReaction(it)
            }
            "asleep" -> couple?.sendSignal(message.toString())
            "chat" -> message.getString("words").take(2_000).ifBlank { null }?.let { onChat(it, message.optBoolean("sent")) }
        }
    }

    /** We have said something to our TV. The second one is whether the partner has it already. */
    var onChat = { _: String, _: Boolean -> }

    /** A message from the partner, or one of ours, for whoever looks at the TV. */
    fun showChat(id: String, words: String, ours: Boolean) {
        tv?.sendSignal(JSONObject().put("type", "chat").put("id", id).put("words", words).put("ours", ours).toString())
    }

    // ---- The remote ----

    fun press(key: String) = command("key") { put("key", key) }
    fun volume(by: Int) = command("volume") { put("by", by) }
    fun jump(by: Long) = command("jump") { put("by", by) }
    fun seek(to: Long) = command("seek") { put("to", to) }
    fun toggle() = command(if (state?.playing == true) "pause" else "play")
    fun askForMovies() = command("movies")
    fun open(movie: TvMovie) = command("open") { put("index", movie.index) }
    fun closeMovie() = command("close")

    // ---- Introducing the TV to the partner ----

    private var introducing = false
    private var introducedAt = 0L

    /** The partner will be asked as soon as the TV has said who it is. */
    fun letItFindPartner() {
        introducing = true
        introduce()
    }

    /** The TV follows what is agreed, also if it was off when that changed. */
    private fun introduce() {
        val state = state ?: return
        val now = SystemClock.elapsedRealtime()
        val answer = Introduction.answer(context)
        val id = state.directId
        // Through this phone, the TV's movie travels twice, perhaps even over mobile data. So the partner is asked by itself, once.
        if (!Introduction.wasOffered(context) && PhoneLink.of(context).state() is LinkState.Paired) introducing = true
        when {
            introducing && id != null -> {
                introducing = false
                Introduction.ask(context, id)
                onChange()
            }
            now - introducedAt < TELL_AGAIN_MS -> return
            introducing -> command("introduce")
            answer != null && !state.direct -> command("trust") { put("id", answer.getString("id")).put("room", answer.getString("room")) }
            answer == null && state.direct -> command("distrust")
            else -> return
        }
        introducedAt = now
    }

    private fun command(what: String, fill: JSONObject.() -> Unit = {}) {
        tv?.sendSignal(JSONObject().put("type", "remote").put("do", what).apply(fill).toString())
    }

    /** From us: on the TV, and on the partner's screen. */
    fun react(reaction: Reaction) {
        val signal = JSONObject().put("type", "react").put("what", reaction.name).toString()
        tv?.sendSignal(signal)
        couple?.sendSignal(signal)
    }

    // ---- Between the TV and the partner ----

    /** Where the TV is right now, not only when it last said so. While it loads, it stands still. */
    val placeNow: Long
        get() {
            val state = state ?: return 0
            if (state.direct && state.playing && !state.loading) {
                return (state.position + SystemClock.elapsedRealtime() - heardAt).coerceIn(0, state.duration)
            }
            return if (opened == 0L || state.loading) state.position else where().coerceIn(0, state.duration)
        }
    val isPlaying get() = if (opened == 0L) state?.playing == true else playing

    private fun where() = place + if (playing) SystemClock.elapsedRealtime() - placeAt else 0

    /** Nothing plays here that could go a little faster or slower, so the place itself moves by as much. */
    private fun keepUp(speed: Float) {
        val now = SystemClock.elapsedRealtime()
        if (playing && speed != 1f) place += ((speed - 1) * (now - keptUpAt).coerceIn(0, 1_000)).toLong()
        keptUpAt = now
    }

    private var keptUpAt = 0L

    /** When the TV was last told where the two of them are. */
    private var alignedAt = 0L

    private fun move(playing: Boolean, to: Long) {
        this.playing = playing
        place = to
        placeAt = SystemClock.elapsedRealtime()
    }

    /** Nobody is watching there any more, so the partner shouldn't think so either. */
    private fun closeMovie(tv: Party) {
        if (tv !== this.tv) return
        state = null
        opened = 0
        tvWants = null
        playing = false
        leavePartner()
        onChange()
    }

    private fun followMovie(tv: Party, tick: Tick) {
        val now = state ?: return
        if (now.movie == null || now.duration <= 0 || now.direct) {
            if (opened > 0) leavePartner()
            opened = 0
            return
        }
        if (opened != now.duration || openedMovie != now.movie) {
            // Another movie without closing the first: the partner's room still has the old one.
            if (opened > 0 && openedMovie != now.movie) leavePartner()
            opened = now.duration
            openedMovie = now.movie
            toldTogether = null
            move(now.playing, now.position)
            tvWants = null
            tv.opened(now.duration, now.position)
            tv.viewerActed(now.playing, now.position)
            return
        }
        if (tick.status != Status.TOGETHER) return
        val wants = tick.playing
        val acted = wants != null && wants != tvWants && wants != playing
        if (wants != null) tvWants = wants
        if (acted || tick.seek != null) {
            move(wants ?: playing, tick.seek ?: where())
            if (together) couple?.viewerActed(playing, where())
        }
        if (!together) keepUp(tick.speed)
    }

    private fun followPartner(tv: Party, id: String, tvTick: Tick) {
        val now = PhoneLink.of(context).state() as? LinkState.Paired
        if (SystemClock.elapsedRealtime() - phoneLeftAt < TAKE_TURNS_MS) return // the phone is just leaving their room
        if (opened == 0L || phoneIsWatching || now == null) return leavePartner()
        val couple = couple?.takeIf { coupleRoom == now.room } ?: run {
            leavePartner()
            coupleRoom = now.room
            Party(now.address, now.room, id).also {
                couple = it
                coupleTold = false
            }
        }
        val tick = couple.tick(where(), state?.loading == true)
        if (!coupleTold && tick.status != Status.CONNECTING) {
            coupleTold = true
            // If the partner is in the movie already, the TV goes to them. Otherwise they come to where the TV is.
            follows = tick.status == Status.TOGETHER || tick.status == Status.DIFFERENT_LENGTHS
            couple.opened(opened, where())
        }
        for (signal in couple.takeSignals()) forward(tv, couple, signal)
        passMovie(tv, couple)
        if (tick.status != Status.CONNECTING && tvTick.status != Status.CONNECTING) {
            pin.compare(tv.pinned()?.first, couple.pinned()?.first, SystemClock.elapsedRealtime())?.let {
                val room = if (it.forTv) tv else couple
                if (it.words == null) room.unpin() else room.pin(it.words)
            }
        }
        if (tick.status != Status.TOGETHER || !coupleTold) {
            if (together) {
                together = false
                partnerWants = null
                onChange()
            }
            return
        }
        if (!together) {
            if (follows && state?.hopsBack == true) {
                if (tick.playing == null) return // where the partner is comes a moment later
                // Whoever hops back in brings along a partner who has only just opened the movie.
                if (tick.playing != true && (tick.seek ?: where()) < BEGINNING_MS && where() > BEGINNING_MS) follows = false
            }
            // They join where the TV is by now, and nothing stops for it.
            together = true
            partnerWants = playing
            if (!follows) couple.viewerActed(playing, where())
            follows = false
            onChange()
            return
        }
        val wants = tick.playing
        val acted = wants != null && wants != partnerWants && wants != playing
        if (wants != null) partnerWants = wants
        if (acted || tick.seek != null) {
            move(wants ?: playing, tick.seek ?: where())
            tvWants = playing
            tv.viewerActed(playing, where())
            return
        }
        // The partner's room says where the movie is. The TV has its own, which may have drifted by up to a second.
        keepUp(tick.speed)
        val time = SystemClock.elapsedRealtime()
        if (playing && abs(tvTick.speed - 1) > SMALL_CHANGE && time - alignedAt > ALIGN_AGAIN_MS) {
            alignedAt = time
            tv.viewerActed(true, where())
        }
    }

    /** The partner doesn't have the movie, so they get the TV's, through this phone. It asks the TV first. */
    private fun passMovie(tv: Party, couple: Party) {
        if (!couple.partnerAsks()) return
        val size = tv.offeredSize()
        if (size != null) return tv.passMovie(couple, size)
        val now = SystemClock.elapsedRealtime()
        if (now - askedTvAt < ASK_AGAIN_MS) return
        askedTvAt = now
        tv.askForMovie()
    }

    private var askedTvAt = -ASK_AGAIN_MS

    private fun forward(tv: Party, couple: Party, signal: String) {
        try {
            val message = JSONObject(signal)
            when (message.getString("type")) {
                "react" -> {
                    tv.sendSignal(signal)
                    Reaction.entries.find { it.name == message.getString("what") }?.let(onReaction)
                }
                "asleep" -> tv.sendSignal(signal)
                "ring" -> couple.sendSignal(JSONObject().put("type", "end").toString()) // not while the TV has the movie
            }
        } catch (_: JSONException) {
            // From a newer KetChi, perhaps.
        }
    }

    private fun leavePartner() {
        couple?.leave()
        couple = null
        partnerWants = null
        pin.forget()
        if (!together) return
        together = false
        onChange()
    }

    companion object {
        /** The same word as in the TV app. */
        const val SECOND = "secondScreen"
        private const val TELL_AGAIN_MS = 3_000L
        private const val SILENT_MS = 4_000L
        private const val GONE_MS = 15_000L
        private const val TAKE_TURNS_MS = 1_500L
        private const val ALIGN_AGAIN_MS = 5_000L
        private const val ASK_AGAIN_MS = 3_000L
        private const val BEGINNING_MS = 10_000L

        /** `correction` in rust/core changes the speed by more than this from a quarter of a second on. */
        private const val SMALL_CHANGE = 0.03f

        @Volatile
        private var only: OwnTv? = null

        fun of(context: Context) = only ?: OwnTv(context.applicationContext).also { only = it }
    }
}

/**
 * Keeps one pinned message the same in two rooms, the TV's and the partner's. Whoever changes it last decides, and taking it
 * down counts as a change. What we pass on takes a moment to arrive, so until then that room's old message isn't news.
 */
class SamePin(private val patience: Long = 4_000) {
    /** Which room needs which message. Null [words] means taking it down. */
    class Change(val forTv: Boolean, val words: String?)

    private var agreed: String? = null
    private var waitsForTv = false
    private var waitsSince: Long? = null

    /** For another partner, another TV, or a new visit. A message that is still in either room is then passed on again. */
    fun forget() {
        agreed = null
        waitsSince = null
    }

    fun compare(tv: String?, partner: String?, now: Long): Change? {
        val since = waitsSince
        if (since != null) {
            val arrived = (if (waitsForTv) tv else partner) == agreed
            if (arrived || now - since > patience) waitsSince = null
        }
        val waiting = waitsSince != null
        if (tv != agreed && !(waiting && waitsForTv)) return pass(tv, forTv = false, now).takeIf { partner != tv }
        if (partner != agreed && !(waiting && !waitsForTv)) return pass(partner, forTv = true, now).takeIf { tv != partner }
        return null
    }

    private fun pass(words: String?, forTv: Boolean, now: Long): Change {
        agreed = words
        waitsForTv = forTv
        waitsSince = now
        return Change(forTv, words)
    }
}
