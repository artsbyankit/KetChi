package app.ketchi

import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout

/**
 * Subtitles whose words light up as they are spoken, as in a song. Files only know when a whole line begins, so this goes at the
 * pace people usually speak.
 */
object SpokenWords {
    /** How bright words are before they are spoken, from 0 to 255. */
    const val WAITING = 110
    private const val LETTERS_A_SECOND = 15f

    /** Eyes are a little ahead of ears. */
    private const val AHEAD_MS = 120L

    /** How many letters have been spoken this long after the line came. */
    fun after(millis: Long) = (millis.coerceAtLeast(0) + AHEAD_MS) / 1_000f * LETTERS_A_SECOND

    /** Draws once more what has been spoken: whole lines, and the last one up to the letter it has reached. */
    fun light(canvas: Canvas, lines: StaticLayout, lit: Float) {
        for (line in 0 until lines.lineCount) {
            val (from, to) = lines.getLineStart(line) to lines.getLineVisibleEnd(line)
            if (lit <= from) return
            var (left, right) = 0f to lines.width.toFloat()
            if (lit < to) {
                val toTheLeft = lines.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
                val letter = lit.toInt()
                val here = lines.getPrimaryHorizontal(letter)
                val end = if (toTheLeft) lines.getLineLeft(line) else lines.getLineRight(line)
                val next = if (letter + 1 < to) lines.getPrimaryHorizontal(letter + 1) else end
                val reached = here + (next - here) * (lit - letter)
                if (toTheLeft) left = reached else right = reached
            }
            canvas.save()
            canvas.clipRect(left, lines.getLineTop(line).toFloat(), right, lines.getLineBottom(line).toFloat())
            lines.draw(canvas)
            canvas.restore()
        }
    }
}
