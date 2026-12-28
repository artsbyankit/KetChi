package app.ketchi

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/** A secret note, over the movie. It goes away with a tap, or by itself after a while. */
class SecretCard(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val away = Runnable(::hide)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val (side, top) = (24 * dp).toInt() to (18 * dp).toInt()
        setPadding(side, top, side, top)
        background = GradientDrawable().apply {
            cornerRadius = 26 * dp
            setColor(context.getColor(R.color.heart))
        }
        setOnClickListener { hide() }
    }

    fun show(note: SecretNote, sound: File) {
        removeCallbacks(away)
        removeAllViews()
        addView(words(context.getString(R.string.secret_from), 14f, Typeface.NORMAL), below(0))
        if (note.words.isNotBlank()) addView(words(note.words, 20f, Typeface.BOLD), below(6))
        if (note.voice != null && sound.isFile) {
            addView(VoiceView(context, sound, note.voice, ours = true, dark = false), below(10))
            if (VoicePlayer.playing != sound) VoicePlayer.toggle(sound)
        }
        Motion.pop(this, from = 0.3f)
        // Long enough to read it twice, or to hear it twice.
        postDelayed(away, STAYS_MS + note.words.length * LETTER_MS + 2L * (note.voice?.millis ?: 0))
    }

    fun hide() {
        removeCallbacks(away)
        visibility = View.GONE
        removeAllViews()
    }

    private fun below(top: Int) = LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }

    private fun words(text: String, size: Float, style: Int) = TextView(context).apply {
        this.text = text
        textSize = size
        gravity = Gravity.CENTER
        maxWidth = (420 * dp).toInt()
        setTypeface(typeface, style)
        setTextColor(context.getColor(R.color.on_pastel))
    }

    private companion object {
        const val STAYS_MS = 8_000L
        const val LETTER_MS = 80L
    }
}
