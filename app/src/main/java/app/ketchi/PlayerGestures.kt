package app.ketchi

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioManager
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Slide up or down on the left for brightness and on the right for volume. Only this phone changes. A finger that rests on the
 * movie looks for the partner's hand.
 */
class PlayerGestures(
    private val activity: Activity, private val level: LevelView, private val call: CallTile, private val hands: HandsView,
    private val canHold: () -> Boolean,
) : View.OnTouchListener {
    private var touched: MotionEvent? = null
    private var rests: Runnable? = null
    private val sound = activity.getSystemService(AudioManager::class.java)
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private val edge = 32 * activity.resources.displayMetrics.density
    private var startX = 0f
    private var startY = 0f
    private var startLevel = 0f
    private var allowed = false
    private var sliding = false
    private var brightness = false
    private var onCall = false

    @SuppressLint("ClickableViewAccessibility") // taps still reach the player as clicks
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        // The call is behind the player, so it doesn't get its touches by itself.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onCall = call.isTouched(event.x, event.y)
        if (onCall) {
            val passed = MotionEvent.obtain(event)
            passed.offsetLocation(-call.x, -call.y)
            call.onTouchEvent(passed)
            passed.recycle()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                sliding = false
                // Slides from the edges belong to Android: notifications, home, back.
                allowed = event.y in edge..view.height - edge && event.x in edge..view.width - edge
                stopWaiting(view)
                if (allowed && canHold()) wait(view, event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                allowed = sliding
                stopWaiting(view)
            }
            MotionEvent.ACTION_MOVE -> {
                if (hands.isHolding) {
                    hands.hold(view.x + event.x, view.y + event.y)
                    return true
                }
                if (abs(event.x - startX) > slop || abs(event.y - startY) > slop) stopWaiting(view)
                val (across, up) = abs(event.x - startX) to startY - event.y
                if (!sliding && allowed && abs(up) > slop && abs(up) > 1.5f * across) begin(view, event)
                if (!sliding && across > slop) allowed = false
                if (sliding) set((startLevel + (startY - event.y) / (view.height * 0.8f)).coerceIn(0f, 1f))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopWaiting(view)
                if (hands.isHolding) {
                    hands.letGo()
                    return true
                }
                if (sliding) {
                    sliding = false
                    level.hideSoon()
                    return true
                }
            }
        }
        return sliding
    }

    private fun wait(view: View, event: MotionEvent) {
        val down = MotionEvent.obtain(event)
        touched = down
        rests = Runnable {
            rests = null
            allowed = false
            notATap(view, down)
            down.recycle()
            touched = null
            hands.hold(view.x + startX, view.y + startY)
        }.also { view.postDelayed(it, REST_MS) }
    }

    private fun stopWaiting(view: View) {
        rests?.let(view::removeCallbacks)
        rests = null
        touched?.recycle()
        touched = null
    }

    private fun begin(view: View, event: MotionEvent) {
        sliding = true
        brightness = startX < view.width / 2f
        startY = event.y
        startLevel = if (brightness) currentBrightness() else currentVolume()
        notATap(view, event)
    }

    /** The player must not take this for one. */
    private fun notATap(view: View, event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        view.onTouchEvent(cancel)
        cancel.recycle()
    }

    private fun set(part: Float) {
        if (brightness) {
            val window = activity.window.attributes
            window.screenBrightness = part.coerceAtLeast(0.01f) // 0 would turn some screens off
            activity.window.attributes = window
        } else {
            val step = (part * sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
            try {
                sound.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
            } catch (_: SecurityException) {
                return // Do Not Disturb doesn't allow it
            }
        }
        level.show(part, brightness)
    }

    private fun currentVolume() =
        sound.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private fun currentBrightness(): Float {
        val ours = activity.window.attributes.screenBrightness
        if (ours >= 0) return ours
        return Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
    }

    private companion object {
        const val REST_MS = 450L
    }

    /** Gives the brightness back to Android. */
    fun reset() {
        val window = activity.window.attributes
        window.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        activity.window.attributes = window
    }
}

/** A bar that fills up while the viewer slides, on the opposite side from their finger. */
class LevelView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.white) }
    private val shape = RectF()
    private val clip = Path()
    private var part = 0f
    private var icon = context.getDrawable(R.drawable.volume)!!

    init {
        background = context.getDrawable(R.drawable.player_pill)
        visibility = GONE
    }

    fun show(part: Float, brightness: Boolean) {
        this.part = part
        icon = context.getDrawable(if (brightness) R.drawable.brightness else R.drawable.volume)!!
        val margin = 48 * density
        val parentWidth = (parent as View).width
        x = if (brightness) parentWidth - margin - width else margin
        animate().cancel()
        alpha = 1f
        visibility = VISIBLE
        contentDescription = "${(part * 100).roundToInt()}%"
        invalidate()
    }

    fun hideSoon() {
        animate().alpha(0f).setStartDelay(500).setDuration(300).withEndAction { visibility = GONE }
    }

    override fun onDraw(canvas: Canvas) {
        val inset = 4 * density
        shape.set(inset, inset, width - inset, height - inset)
        clip.rewind()
        clip.addRoundRect(shape, shape.width() / 2, shape.width() / 2, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(0f, shape.bottom - shape.height() * part, width.toFloat(), height.toFloat(), fill)
        canvas.restore()
        val size = (22 * density).toInt()
        val left = (width - size) / 2
        val top = height - size - (14 * density).toInt()
        icon.setBounds(left, top, left + size, top + size)
        icon.setTint(if (part > 0.12f) context.getColor(R.color.on_pastel) else Color.WHITE)
        icon.draw(canvas)
    }
}
