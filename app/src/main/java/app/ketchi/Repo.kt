package app.ketchi

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.BounceInterpolator

/** KetChi's page on GitHub. If this is empty, a double tap on the logo does nothing. */
private const val REPO_URL = "https://github.com/artsbyankit/KetChi"

/** Tapping this logo twice opens KetChi's page on GitHub. Use it wherever the logo is drawn. */
@SuppressLint("ClickableViewAccessibility") // an extra; nothing in the app needs it
fun View.opensRepo() {
    val taps = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean {
                hop()
                return true
            }

            override fun onDoubleTap(event: MotionEvent): Boolean {
                if (REPO_URL.isNotEmpty()) {
                    // Without a browser, nothing happens.
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))) }
                }
                return true
            }
        },
    )
    setOnTouchListener { _, event -> taps.onTouchEvent(event) }
}

/** The bunny jumps when someone touches it. */
private fun View.hop() {
    val up = 16 * resources.displayMetrics.density
    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    animate().cancel()
    animate().scaleX(1.1f).scaleY(0.88f).translationY(up * 0.2f).setDuration(80).withEndAction {
        animate().scaleX(0.95f).scaleY(1.08f).translationY(-up).setDuration(150).setInterpolator(Motion.GLIDE).withEndAction {
            animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(480).setInterpolator(BounceInterpolator())
        }
    }
}
