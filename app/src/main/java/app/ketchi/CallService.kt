package app.ketchi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps a call going while the viewer is in another app: without it, Android takes away the
 * microphone and the internet. The camera stops on its own. The notification leads back.
 */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.call), NotificationManager.IMPORTANCE_LOW),
        )
        val back = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.call)
            .setContentTitle(getString(R.string.call_going_on))
            .setContentText(getString(R.string.call_go_back))
            .setContentIntent(PendingIntent.getActivity(this, 0, back, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
        try {
            val screen = intent?.getBooleanExtra(SCREEN, false) == true
            val screenType = if (screen) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            ServiceCompat.startForeground(this, 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or screenType)
            coversScreen = screen
        } catch (e: RuntimeException) {
            // Not allowed right now, for example from the background. The call itself goes on.
            Log.w("KetChiCall", "the call can't go on in the background", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "call"

        private const val SCREEN = "screen"

        /** Android only lets us share the screen while the service says so. */
        @Volatile
        var coversScreen = false
            private set

        fun start(context: Context, screen: Boolean = false) {
            try {
                // Not startForegroundService: Android stops the app if such a service ends at once.
                context.startService(Intent(context, CallService::class.java).putExtra(SCREEN, screen))
            } catch (e: IllegalStateException) {
                Log.w("KetChiCall", "the call can't go on in the background", e)
            }
        }

        fun stop(context: Context) {
            coversScreen = false
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}
