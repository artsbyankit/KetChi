package app.ketchi

import android.graphics.Color

/**
 * Turns the blues of the sky into the other colours of the rainbow, and back to blue, in half an hour. That is too slow
 * to see. It goes by the clock, so both of them have the same sky at the same moment, wherever they are.
 */
object SkyColour {
    private const val ROUND_MS = 30 * 60_000L

    /** How far the hue has turned at the end of each equal part of the round. It hurries past orange and yellow, which turn brown when they are dark enough for white words. */
    private val turns = floatArrayOf(0f, 25f, 50f, 74f, 96f, 114f, 126f, 133f, 294f, 306f, 324f, 345f, 360f)

    fun turned(now: Long = System.currentTimeMillis()): Float {
        val part = (now % ROUND_MS).toFloat() / ROUND_MS * (turns.size - 1)
        val step = part.toInt().coerceAtMost(turns.size - 2)
        return turns[step] + (turns[step + 1] - turns[step]) * (part - step)
    }

    /** [colour] with its hue turned, and about as bright to the eye as before, so words on it stay just as readable. */
    fun turn(colour: Int, by: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(colour, hsv)
        if (hsv[1] < 0.02f || by == 0f) return colour
        val before = brightness(colour)
        hsv[0] = (hsv[0] + by) % 360
        // Strong colours look harsh in anything but blue.
        hsv[1] *= 1 - 0.32f * minOf(1f, minOf(by, 360 - by) / 60)
        val bright = brightness(Color.HSVToColor(hsv))
        val most = before * 1.35f
        if (bright > most) hsv[2] *= Math.pow((most / bright).toDouble(), 1 / 2.2).toFloat()
        return Color.HSVToColor(Color.alpha(colour), hsv)
    }

    private fun brightness(colour: Int) = Color.luminance(colour) + 0.02f
}
