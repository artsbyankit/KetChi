package app.ketchi

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** A screen on top of the first one, such as the settings. Its contents work like a [Sheet]'s. */
class Page(private val pages: Pages, title: String, text: String? = null) :
    Contents<Page>(pages.activity, R.layout.page, title, text) {

    init {
        root.findViewById<View>(R.id.back).setOnClickListener { pages.back() }
        root.findViewById<View>(R.id.content).padForSystemBars() // the colours go on behind the clock
    }

    /** Nothing opened after it, and it wasn't closed. */
    val isInFront get() = pages.isInFront(root)

    override fun close() = pages.back()

    /** With [replace], this is a newer version of the page that's showing. */
    fun show(replace: Boolean = false) = pages.show(root, replace)
}

/** Keeps every view clear of the clock and the navigation bar, also on older phones. */
fun View.padForSystemBars() {
    val (left, top) = paddingLeft to paddingTop
    val (right, bottom) = paddingRight to paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
        insets
    }
    if (isAttachedToWindow) ViewCompat.requestApplyInsets(this)
}

/** The pages that are open, with the newest in front. */
class Pages(val activity: Activity, private val host: ViewGroup, private val changed: () -> Unit) {
    val inflater: LayoutInflater get() = activity.layoutInflater
    private val open = mutableListOf<View>()
    val isEmpty get() = open.isEmpty()

    fun isInFront(page: View) = open.lastOrNull() === page

    fun show(page: View, replace: Boolean) {
        val old = if (replace) open.removeLastOrNull() else null
        page.isClickable = true // so taps don't reach the page behind
        host.addView(page)
        ViewCompat.requestApplyInsets(page)
        open += page
        if (old != null) {
            host.removeView(old)
        } else {
            page.alpha = 0f
            page.translationX = host.width * 0.2f
            page.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(DecelerateInterpolator(2f))
        }
        changed()
    }

    fun back() {
        val page = open.removeLastOrNull() ?: return
        page.animate().alpha(0f).translationX(host.width * 0.2f).setDuration(180).withEndAction { host.removeView(page) }
        changed()
    }

    fun closeAll() {
        open.clear()
        host.removeAllViews()
        changed()
    }
}
