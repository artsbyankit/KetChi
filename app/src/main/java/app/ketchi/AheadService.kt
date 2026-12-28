package app.ketchi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import org.json.JSONException
import org.json.JSONObject

/** Sends or takes the movie that was agreed on in [Ahead], with the screen off. It ends by itself. */
@UnstableApi
class AheadService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.ahead_channel), NotificationManager.IMPORTANCE_LOW),
        )
        try {
            ServiceCompat.startForeground(this, NOTICE, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            Log.w("KetChi", "the movie only goes on while KetChi is open", e) // not allowed right now
            stopSelf()
            return START_NOT_STICKY
        }
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KetChi:ahead")
                .apply { acquire(LONGEST_MS) }
            thread(name = "ahead") {
                val notices = getSystemService(NotificationManager::class.java)
                AheadWork.run(applicationContext, LONGEST_MS) { if (awake != null) notices.notify(NOTICE, notice()) }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 and newer allow this kind of work for six hours a day. [WaitingCheck] goes on with it now and then. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    private fun notice(): Notification {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.heart_small)
            .setColor(getColor(R.color.heart))
            .setContentTitle(AheadWork.name(this).orEmpty().ifEmpty { getString(R.string.ahead_title) })
            .setContentText(AheadWork.words(this))
            .apply { AheadWork.part?.let { setProgress(1_000, (it * 1_000).toInt(), false) } }
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        AheadWork.stop()
        awake?.takeIf { it.isHeld }?.release()
        awake = null
        super.onDestroy()
    }

    companion object {
        private const val NOTICE = 11
        private const val CHANNEL = "ahead"
        private const val LONGEST_MS = 10 * 60 * 60_000L

        /** Only while KetChi is on the screen does Android let it start. */
        fun startIfWanted(context: Context) {
            if (!Ahead.isWanted(context) || AheadWork.isRunning) return
            try {
                context.startForegroundService(Intent(context, AheadService::class.java))
            } catch (e: IllegalStateException) {
                Log.w("KetChi", "the movie goes on later", e)
            }
        }
    }
}

/** The work itself, on a thread of whoever runs it. There is only one at a time. */
@UnstableApi
object AheadWork {
    enum class State { LOOKING, NO_CHARGER, NO_WIFI, MAKING, GOING }

    @Volatile
    var state = State.LOOKING
        private set

    /** How much is done, from 0 to 1. */
    @Volatile
    var part: Float? = null
        private set

    @Volatile
    private var running = false
    val isRunning get() = running

    /** The viewer doesn't want to wait for the charger and Wi-Fi. */
    private const val ANYWHERE = "anywhere"
    private fun prefs(context: Context) = context.getSharedPreferences("aheadWork", Context.MODE_PRIVATE)
    fun goAnywhere(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ANYWHERE, on).apply()

    fun name(context: Context) = (Ahead.sending(context)?.name ?: Ahead.taking(context)?.name)?.let(::titleOf)

    fun words(context: Context): String {
        val percent = ((part ?: 0f) * 100).toInt()
        return when {
            Ahead.sending(context)?.run { !agreed && (!small || ready != null) } == true -> context.getString(R.string.ahead_asked)
            state == State.NO_CHARGER -> context.getString(R.string.ahead_charger)
            state == State.NO_WIFI -> context.getString(R.string.ahead_wifi)
            state == State.MAKING -> context.getString(R.string.ahead_making, percent)
            state == State.GOING && Ahead.taking(context) != null -> context.getString(R.string.ahead_coming, percent)
            state == State.GOING -> context.getString(R.string.ahead_going, percent)
            else -> context.getString(R.string.ahead_looking)
        }
    }

    fun stop() {
        running = false
    }

    /** Returns when everything is done, [stop] is called or the time is up. */
    fun run(context: Context, most: Long, changed: () -> Unit) {
        synchronized(this) {
            if (running) return
            running = true
        }
        val until = SystemClock.elapsedRealtime() + most
        val goesOn = { running && SystemClock.elapsedRealtime() < until && Ahead.isWanted(context) }
        try {
            while (goesOn()) {
                val missing = missing(context)
                if (missing != null) {
                    state = missing
                    changed()
                    Thread.sleep(3_000)
                    continue
                }
                val fine = { goesOn() && missing(context) == null }
                val sending = Ahead.sending(context)
                if (sending != null && sending.small && sending.ready == null) make(context, sending, fine, changed)
                else if (sending?.agreed == true) send(context, sending, fine, changed)
                else if (Ahead.taking(context) != null) take(context, fine, changed)
                else Thread.sleep(1_000)
            }
        } catch (_: InterruptedException) {
            // stopped
        } finally {
            running = false
            part = null
            if (Ahead.sending(context) == null) smallFile(context).delete()
        }
    }

    private fun missing(context: Context): State? {
        if (prefs(context).getBoolean(ANYWHERE, false)) return null
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if ((battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) == 0) return State.NO_CHARGER
        val network = context.getSystemService(ConnectivityManager::class.java)
        val free = network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        return if (free) null else State.NO_WIFI
    }

    fun smallFile(context: Context) = File(File(context.filesDir, "ahead").apply(File::mkdirs), "small.mp4")

    /** Takes a quarter of the movie's length, or less. */
    private fun make(context: Context, sending: Ahead.Sending, goesOn: () -> Boolean, changed: () -> Unit) {
        state = State.MAKING
        part = 0f
        val unfinished = File(smallFile(context).path + ".new")
        val copy = SmallerFile(context, Uri.parse(sending.movie), unfinished)
        while (copy.isBusy && goesOn()) {
            part = copy.part
            changed()
            Thread.sleep(1_000)
        }
        if (copy.isBusy) return copy.stop() // it begins again later
        if (!copy.isFine || !unfinished.renameTo(smallFile(context))) return Ahead.giveUp(context, Ahead.News.CANT_MAKE_SMALL)
        Ahead.ready(context, smallFile(context).path)
        part = null
    }

    /** Ours, for as long as they are there. */
    private fun send(context: Context, sending: Ahead.Sending, goesOn: () -> Boolean, changed: () -> Unit) {
        val open = {
            if (sending.ready != null) ParcelFileDescriptor.open(File(sending.ready), ParcelFileDescriptor.MODE_READ_ONLY)
            else context.contentResolver.openFileDescriptor(Uri.parse(sending.movie), "r")
        }
        val info = try {
            open()?.use { file ->
                MovieInfo(sending.name, Native.fingerprint(file.fd) ?: throw IOException("unreadable"), null, null, null) to file.statSize
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: return Ahead.giveUp(context, Ahead.News.STOPPED) // it was deleted
        val (movie, size) = info
        meet(context, goesOn) { party ->
            val file = open() ?: return@meet false
            party.offerMovie(file.detachFd(), size)
            var toldAt = 0L
            while (goesOn()) {
                val here = party.tick(0, false).status !in ALONE
                state = if (here) State.GOING else State.LOOKING
                val now = SystemClock.elapsedRealtime()
                if (here && now - toldAt > 3_000) {
                    toldAt = now
                    party.sendSignal(JSONObject().put("type", "file").put("info", movie.toJson()).put("size", size).toString())
                }
                for (signal in party.takeSignals()) try {
                    val message = JSONObject(signal)
                    when (message.getString("type")) {
                        "part" -> part = message.getDouble("part").toFloat().coerceIn(0f, 1f)
                        "got" -> {
                            Ahead.delivered(context)
                            return@meet true
                        }
                    }
                } catch (_: JSONException) {
                    // From a newer KetChi, perhaps.
                }
                changed()
                Thread.sleep(500)
            }
            true
        }
    }

    /** Theirs. What came another time is here already. */
    private fun take(context: Context, goesOn: () -> Boolean, changed: () -> Unit) = meet(context, goesOn) { party ->
        var movie: PartnerMovie? = null
        var kept: KeptMovie? = null
        var done = false
        var wholeAt = 0L
        try {
            while (goesOn()) {
                val here = party.tick(0, false).status !in ALONE
                state = if (here && movie != null) State.GOING else State.LOOKING
                for (signal in party.takeSignals()) try {
                    val message = JSONObject(signal)
                    if (message.getString("type") != "file" || movie != null) continue
                    val size = message.getLong("size")
                    if (party.offeredSize() != size) continue // the offer comes a moment later
                    val opened = KeptMovie.open(context, MovieInfo.fromJson(message.getJSONObject("info")), size)
                    if (opened == null) {
                        Ahead.giveUp(context, Ahead.News.NO_ROOM)
                        return@meet true
                    }
                    kept = opened
                    if (opened.isDone) done = true
                    movie = PartnerMovie(party, size, opened) { done = true }
                } catch (_: JSONException) {
                    // From a newer KetChi, perhaps.
                }
                kept?.pieces?.let { part = 1 - it.missing / it.count.toFloat() }
                if (kept?.isStuck == true) {
                    Ahead.giveUp(context, Ahead.News.NO_ROOM)
                    return@meet true
                }
                // All of it came, but it isn't their movie. It is deleted by now, and comes again.
                if (kept?.isWhole == true && !done) {
                    if (wholeAt == 0L) wholeAt = SystemClock.elapsedRealtime()
                    if (SystemClock.elapsedRealtime() - wholeAt > 60_000) return@meet false
                }
                if (movie != null) party.sendSignal(JSONObject().put("type", if (done) "got" else "part").put("part", part?.toDouble() ?: 0.0).toString())
                changed()
                if (done) {
                    Ahead.arrived(context)
                    Thread.sleep(2_000) // so they hear of it
                    return@meet true
                }
                Thread.sleep(1_000)
            }
            true
        } finally {
            movie?.close()
        }
    }

    /** Goes to the room for this once the partner can be reached, and leaves it in the end. */
    private fun meet(context: Context, goesOn: () -> Boolean, work: (Party) -> Boolean) {
        state = State.LOOKING
        val link = PhoneLink.of(context)
        val id = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE).getString("clientId", null) ?: return Thread.sleep(3_000)
        while (goesOn()) {
            val now = link.state() as? LinkState.Paired
            if (now != null && now.reach != Reach.OFFLINE) {
                val party = Party(now.address, Ahead.roomFor(now.room), id)
                try {
                    if (!work(party)) Thread.sleep(3_000)
                } finally {
                    party.leave()
                }
                return
            }
            Thread.sleep(2_000)
        }
    }

    private val ALONE = setOf(Status.CONNECTING, Status.WAITING_FOR_PARTNER)
}
