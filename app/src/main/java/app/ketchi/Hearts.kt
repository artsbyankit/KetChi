package app.ketchi

import android.graphics.Paint
import android.text.SpannableString
import android.text.style.ImageSpan
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView

/**
 * KetChi's hearts are light sky blue. The emoji for that only came with Android 14, older phones would show an empty box, and
 * grey words make it grey as well. So our own drawn heart takes its place.
 */
object Hearts {
    private const val SKY = "\uD83E\uDE75"
    private const val BLUE = "\uD83D\uDC99"

    private val isKnown by lazy { Paint().hasGlyph(SKY) }

    /** For notices and other places that Android draws: there it can only be a darker one. */
    fun plain(words: String) = if (isKnown) words else words.replace(SKY, BLUE)

    /** Looks after everything inside [root], also what is shown later. */
    fun watch(root: View) = root.viewTreeObserver.addOnGlobalLayoutListener { dress(root) }

    private fun dress(view: View) {
        if (view.visibility != View.VISIBLE) return
        if (view is ViewGroup) for (index in 0 until view.childCount) dress(view.getChildAt(index))
        if (view !is TextView || view is EditText || SKY !in view.text) return
        val words = SpannableString(view.text)
        if (words.getSpans(0, words.length, ImageSpan::class.java).isNotEmpty()) return
        var at = words.indexOf(SKY)
        while (at >= 0) {
            val heart = view.context.getDrawable(R.drawable.heart)?.mutate() ?: return
            val side = (view.textSize * 1.1f).toInt()
            heart.setBounds(0, 0, side, side)
            words.setSpan(ImageSpan(heart, ImageSpan.ALIGN_CENTER), at, at + SKY.length, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = words.indexOf(SKY, at + SKY.length)
        }
        view.text = words
    }
}
