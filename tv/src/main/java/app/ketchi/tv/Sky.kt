package app.ketchi.tv

import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import app.ketchi.SkyColour

/**
 * The sky is a finished picture, and this gives it the colour of the moment, the same as on the phone. Its blue becomes exactly
 * what [SkyColour] says, black and white stay, and everything between follows. The TV's graphics chip does that while showing it.
 */
object Sky {
    private const val DARK_BLUE = 0xFF1951FC.toInt()
    private const val LIGHT_BLUE = 0xFF3781FC.toInt()

    fun filter(context: Context): ColorMatrixColorFilter {
        val blue = if (Theme.isDark(context)) DARK_BLUE else LIGHT_BLUE
        val from = parts(blue)
        val to = parts(SkyColour.turn(blue, SkyColour.turned()))
        // How blue something is: 1 for the blue itself, 0 for any grey.
        val grey = from.average().toFloat()
        val length = from.sumOf { ((it - grey) * (it - grey)).toDouble() }.toFloat()
        val blueness = from.map { (it - grey) / length }
        val matrix = FloatArray(20)
        for (row in 0..2) for (column in 0..2) {
            matrix[row * 5 + column] = (if (row == column) 1f else 0f) + (to[row] - from[row]) * blueness[column]
        }
        matrix[18] = 1f // as opaque as before
        return ColorMatrixColorFilter(ColorMatrix(matrix))
    }

    private fun parts(colour: Int) = listOf(Color.red(colour), Color.green(colour), Color.blue(colour)).map(Int::toFloat)
}
