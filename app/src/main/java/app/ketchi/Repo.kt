package app.ketchi

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

/** KetChi's page on GitHub. If this is empty, a double tap on the logo does nothing. */
private const val REPO_URL = "https://github.com/artsbyankit/KetChi"

/** Tapping this logo twice opens KetChi's page on GitHub. Use it wherever the logo is drawn. */
@SuppressLint("ClickableViewAccessibility") // an extra; nothing in the app needs it
fun View.opensRepo() {
    val taps = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true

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
