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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps our TV and the partner in step while this phone lies on the table with its screen off. It stands between the two of
 * them, so without this the partner's movie would pause. It ends by itself when the TV closes the movie.
 */
class TvService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.tv_channel), NotificationManager.IMPORTANCE_LOW),
        )
        try {
            ServiceCompat.startForeground(this, NOTICE, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            Log.w("KetChi", "the TV and the partner stay in step only while KetChi is open", e) // not allowed right now
            end()
            return START_NOT_STICKY
        }
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KetChi:tv")
                .apply { acquire(LONGEST_MS) }
        }
        main.removeCallbacksAndMessages(null)
        main.postDelayed(::look, 1_000)
        return START_NOT_STICKY
    }

    private fun look() {
        if (!OwnTv.of(this).hasMovie) return end()
        main.postDelayed(::look, 1_000)
    }

    /** The movie is over, or Android doesn't let us go on. Nobody looks at this phone, so it can let go of the TV. */
    private fun end() {
        if (!WaitingCheck.onScreen) OwnTv.of(this).stop()
        stopSelf()
    }

    /** Android 15 and newer allow this kind of work for six hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) = end()

    private fun notice(): Notification {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.heart_small)
            .setColor(getColor(R.color.heart))
            .setContentTitle(getString(R.string.tv_notice))
            .setContentText(getString(R.string.tv_notice_text))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        awake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val NOTICE = 9
        private const val CHANNEL = "tv"
        private const val LONGEST_MS = 6 * 60 * 60_000L

        /** Returns whether Android let it start. */
        fun start(context: Context): Boolean = try {
            context.startService(Intent(context, TvService::class.java)) != null
        } catch (e: IllegalStateException) {
            Log.w("KetChi", "the TV and the partner stay in step only while KetChi is open", e)
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TvService::class.java))
        }
    }
}
