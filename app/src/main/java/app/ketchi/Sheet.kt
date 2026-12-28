package app.ketchi

import android.app.Activity
import android.app.Dialog
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Every question KetChi asks looks like this: a sheet at the bottom of the screen. */
class Sheet(activity: Activity, title: String, text: String? = null) :
    Contents<Sheet>(activity, R.layout.sheet, title, text) {
    private val dialog = Dialog(activity, R.style.Sheet)

    constructor(activity: Activity, title: Int, text: Int? = null) :
        this(activity, activity.getString(title), text?.let(activity::getString))

    public override fun close() = dialog.dismiss()

    fun onClosed(closed: () -> Unit): Sheet {
        dialog.setOnDismissListener { closed() }
        return this
    }

    private var side = false

    /** Beside the movie, which stays visible and goes on. */
    fun atSide(): Sheet {
        side = true
        return this
    }

    fun show() {
        dialog.setContentView(root)
        Hearts.watch(root)
        val window = dialog.window ?: return
        val screen = activity.resources.displayMetrics
        window.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        // The shorter side, as the screen may still be turning.
        val room = minOf(screen.widthPixels, screen.heightPixels)
        window.setLayout(minOf(room, (MAX_WIDTH * screen.density).toInt()), WRAP_CONTENT)
        if (side && screen.widthPixels > screen.heightPixels) {
            window.setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            window.setLayout((SIDE_WIDTH * screen.density).toInt(), WRAP_CONTENT)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        val typing = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        @Suppress("DEPRECATION") // its replacement needs Android 11
        if (field != null) window.setSoftInputMode(typing or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Over a movie the phone's own bars stay hidden, also when this window takes over.
        val bars = WindowInsetsCompat.Type.systemBars()
        val behind = ViewCompat.getRootWindowInsets(activity.window.decorView)
        if (behind?.isVisible(WindowInsetsCompat.Type.statusBars()) == false) {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            dialog.show()
            WindowCompat.getInsetsController(window, window.decorView).hide(bars)
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        } else {
            dialog.show()
        }
        Motion.giveLife(root)
        Motion.flowIn(root.findViewById(R.id.items), delay = 60)
        field?.requestFocus()
    }

    private companion object {
        const val MAX_WIDTH = 480
        const val SIDE_WIDTH = 340
    }
}
