package app.ketchi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** Keeps our code working while its owner is in another app, sending it. Otherwise Android would put KetChi to sleep. */
class PairingService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var began = 0L
    private var shown: LinkState? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notices = getSystemService(NotificationManager::class.java)
        notices.createNotificationChannel(
            NotificationChannel(QUIET, getString(R.string.pair_channel), NotificationManager.IMPORTANCE_LOW),
        )
        notices.createNotificationChannel(
            NotificationChannel(LOUD, getString(R.string.pair_channel_asked), NotificationManager.IMPORTANCE_HIGH),
        )
        val state = link().state()
        try {
            ServiceCompat.startForeground(this, NOTICE, notice(state), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            Log.w("KetChi", "the code only works while KetChi is open", e) // not allowed right now
            stopSelf()
            return START_NOT_STICKY
        }
        shown = state
        began = SystemClock.elapsedRealtime()
        main.removeCallbacksAndMessages(null)
        main.postDelayed(::look, 1_000)
        return START_NOT_STICKY
    }

    /** To the partner, or to the friend whose code is open. */
    private fun link() = friend?.let { PhoneLink.ofFriend(this, it) } ?: PhoneLink.of(this)

    private fun look() {
        val link = link()
        val state = link.state()
        val waits = state is LinkState.Inviting || state is LinkState.Asked
        val over = SystemClock.elapsedRealtime() - began > LASTS_MS
        if (!waits || over) {
            if (waits) link.cancel()
            return stopSelf()
        }
        if (state != shown) {
            shown = state
            // A sound only comes with a new notification on the louder channel.
            getSystemService(NotificationManager::class.java).notify(NOTICE, notice(state))
        }
        main.postDelayed(::look, 1_000)
    }

    private fun notice(state: LinkState): Notification {
        val asked = state is LinkState.Asked
        val code = (state as? LinkState.Inviting)?.code.orEmpty()
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return NotificationCompat.Builder(this, if (asked) LOUD else QUIET)
            .setSmallIcon(R.drawable.heart_small)
            .setColor(getColor(R.color.heart))
            .setContentTitle(getString(if (asked && friend != null) R.string.friend_asked_title else if (asked) R.string.pair_notice_asked else R.string.pair_notice, "${code.take(4)} ${code.drop(4)}"))
            .setContentText(getString(if (asked) R.string.pair_notice_asked_text else R.string.pair_notice_text))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val NOTICE = 8
        private const val QUIET = "pairing"
        private const val LOUD = "pairing-asked"

        /** Whose code it is, if not the partner's. */
        var friend: Int? = null

        /** How long a code works after its owner left KetChi or the page with it. */
        const val LASTS_MS = 10 * 60_000L

        fun start(context: Context) {
            try {
                context.startService(Intent(context, PairingService::class.java))
            } catch (e: IllegalStateException) {
                Log.w("KetChi", "the code only works while KetChi is open", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PairingService::class.java))
        }
    }
}
