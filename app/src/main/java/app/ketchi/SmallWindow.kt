package app.ketchi

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.core.content.ContextCompat

/** The movie in a small window over other apps, with buttons to go back, play or pause, and skip. */
class SmallWindow(private val activity: Activity, private val onButton: (Button) -> Unit) {
    enum class Button(val title: Int, val icon: Int) {
        BACK(R.string.small_back, R.drawable.small_back),
        PLAY(R.string.small_play, R.drawable.play),
        PAUSE(R.string.small_pause, R.drawable.pause),
        FORWARD(R.string.small_forward, R.drawable.small_forward),
    }

    private data class Look(val allowed: Boolean, val playing: Boolean, val shape: Rational, val from: Rect)

    private var look: Look? = null
    private val pressed = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Button.entries.getOrNull(intent.getIntExtra(BUTTON, -1))?.let(onButton)
        }
    }

    init {
        ContextCompat.registerReceiver(activity, pressed, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Call this often. [from] is where the movie is now, so it can shrink from there. */
    fun update(allowed: Boolean, playing: Boolean, width: Int, height: Int, from: Rect) {
        val shape = if (width <= 0 || height <= 0) {
            Rational(16, 9)
        } else {
            // Android allows nothing wider or taller than this.
            Rational(((width * 1_000L / height).coerceIn(420, 2_390)).toInt(), 1_000)
        }
        val now = Look(allowed, playing, shape, from)
        if (now == look) return
        look = now
        activity.setPictureInPictureParams(params(now))
    }

    /** From Android 12 on, the phone does this by itself. */
    fun openOnAndroid11() {
        val look = look?.takeIf { it.allowed } ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) activity.enterPictureInPictureMode(params(look))
    }

    fun close() = activity.unregisterReceiver(pressed)

    private fun params(look: Look): PictureInPictureParams {
        val buttons = listOf(Button.BACK, if (look.playing) Button.PAUSE else Button.PLAY, Button.FORWARD)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(look.shape)
            .setSourceRectHint(look.from)
            .setActions(buttons.map(::action))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setAutoEnterEnabled(look.allowed)
        return params.build()
    }

    private fun action(button: Button): RemoteAction {
        val title = activity.getString(button.title)
        val press = Intent(ACTION).setPackage(activity.packageName).putExtra(BUTTON, button.ordinal)
        return RemoteAction(
            Icon.createWithResource(activity, button.icon), title, title,
            PendingIntent.getBroadcast(activity, button.ordinal, press, PendingIntent.FLAG_IMMUTABLE),
        )
    }

    private companion object {
        const val ACTION = "app.ketchi.SMALL_WINDOW"
        const val BUTTON = "button"
    }
}
