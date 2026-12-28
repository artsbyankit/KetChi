package app.ketchi

import android.graphics.Bitmap
import android.graphics.Color

/**
 * A small QR code, which any phone's camera can read. Only the one size that a pairing link needs:
 * 25 by 25 squares, up to 26 letters, readable with 15% of it covered.
 */
object QrCode {
    const val SIZE = 25
    private const val EDGE = 4 // empty squares around it, which cameras need
    private const val DATA = 28
    private const val REPAIR = 16

    fun picture(words: String): Bitmap {
        val dark = squares(words)
        val side = SIZE + 2 * EDGE
        val colors = IntArray(side * side) { at ->
            val row = at / side - EDGE
            val column = at % side - EDGE
            if (row in 0 until SIZE && column in 0 until SIZE && dark[row][column]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(colors, side, side, Bitmap.Config.ARGB_8888)
    }

    /** Which squares are dark, as rows of columns. */
    fun squares(words: String): Array<BooleanArray> {
        val bits = bits(words)
        return (0 until 8).map { draw(bits, it) }.minBy(::unevenness)
    }

    private fun bits(words: String): List<Boolean> {
        val letters = words.toByteArray()
        require(letters.size <= DATA - 2) { "too long for this size" }
        val bits = ArrayList<Boolean>()
        fun put(value: Int, count: Int) {
            for (bit in count - 1 downTo 0) bits += value shr bit and 1 == 1
        }
        put(4, 4) // plain bytes
        put(letters.size, 8)
        for (letter in letters) put(letter.toInt() and 0xFF, 8)
        put(0, 4)
        var filler = 0xEC
        while (bits.size < DATA * 8) {
            put(filler, 8)
            filler = filler xor (0xEC xor 0x11)
        }
        val data = IntArray(DATA) { at -> (0 until 8).fold(0) { byte, bit -> byte * 2 + if (bits[at * 8 + bit]) 1 else 0 } }
        for (byte in repair(data)) put(byte, 8)
        return bits
    }

    /** Reed-Solomon: what a camera needs to fill in squares it can't see. */
    private fun repair(data: IntArray): IntArray {
        var divisor = intArrayOf(1)
        var root = 1
        repeat(REPAIR) {
            val next = IntArray(divisor.size + 1)
            for ((at, value) in divisor.withIndex()) {
                next[at] = next[at] xor value
                next[at + 1] = next[at + 1] xor times(value, root)
            }
            divisor = next
            root = times(root, 2)
        }
        val rest = data + IntArray(REPAIR)
        for (at in data.indices) {
            val factor = rest[at]
            for ((step, value) in divisor.withIndex()) rest[at + step] = rest[at + step] xor times(value, factor)
        }
        return rest.copyOfRange(DATA, DATA + REPAIR)
    }

    private fun times(a: Int, b: Int): Int {
        var result = 0
        for (bit in 7 downTo 0) {
            result = result shl 1
            if (result > 0xFF) result = result xor 0x11D
            if (b shr bit and 1 == 1) result = result xor a
        }
        return result
    }

    private fun draw(bits: List<Boolean>, mask: Int): Array<BooleanArray> {
        val dark = Array(SIZE) { BooleanArray(SIZE) }
        val fixed = Array(SIZE) { BooleanArray(SIZE) }
        fun set(row: Int, column: Int, on: Boolean) {
            if (row !in 0 until SIZE || column !in 0 until SIZE) return
            dark[row][column] = on
            fixed[row][column] = true
        }
        fun rings(row: Int, column: Int, reach: Int, light: Set<Int>) {
            for (y in -reach..reach) for (x in -reach..reach) set(row + y, column + x, maxOf(kotlin.math.abs(y), kotlin.math.abs(x)) !in light)
        }
        for (at in 0 until SIZE) {
            set(6, at, at % 2 == 0)
            set(at, 6, at % 2 == 0)
        }
        rings(3, 3, 4, setOf(2, 4))
        rings(3, SIZE - 4, 4, setOf(2, 4))
        rings(SIZE - 4, 3, 4, setOf(2, 4))
        rings(SIZE - 7, SIZE - 7, 2, setOf(1))

        // Says which mask is used, twice, with its own repair bits. The level "M" is 0.
        var rest = mask shl 10
        for (bit in 14 downTo 10) if (rest shr bit and 1 == 1) rest = rest xor (0x537 shl (bit - 10))
        val format = (mask shl 10 or rest) xor 0x5412
        fun bit(at: Int) = format shr at and 1 == 1
        for (at in 0..5) set(at, 8, bit(at))
        set(7, 8, bit(6))
        set(8, 8, bit(7))
        set(8, 7, bit(8))
        for (at in 9..14) set(8, 14 - at, bit(at))
        for (at in 0..7) set(8, SIZE - 1 - at, bit(at))
        for (at in 8..14) set(SIZE - 15 + at, 8, bit(at))
        set(SIZE - 8, 8, true)

        var next = 0
        var up = true
        for (right in listOf(24, 22, 20, 18, 16, 14, 12, 10, 8, 5, 3, 1)) {
            for (step in 0 until SIZE) {
                val row = if (up) SIZE - 1 - step else step
                for (column in listOf(right, right - 1)) {
                    if (fixed[row][column]) continue
                    dark[row][column] = (bits.getOrNull(next++) ?: false) xor flips(mask, row, column)
                }
            }
            up = !up
        }
        return dark
    }

    private fun flips(mask: Int, row: Int, column: Int) = 0 == when (mask) {
        0 -> (row + column) % 2
        1 -> row % 2
        2 -> column % 3
        3 -> (row + column) % 3
        4 -> (row / 2 + column / 3) % 2
        5 -> row * column % 2 + row * column % 3
        6 -> (row * column % 2 + row * column % 3) % 2
        else -> ((row + column) % 2 + row * column % 3) % 2
    }

    /** Long lines and blocks of one color are hard to read for a camera. */
    private fun unevenness(dark: Array<BooleanArray>): Int {
        var points = 0
        for (line in 0 until SIZE) for (across in listOf(true, false)) {
            var run = 0
            var last: Boolean? = null
            for (at in 0 until SIZE) {
                val now = if (across) dark[line][at] else dark[at][line]
                run = if (now == last) run + 1 else 1
                last = now
                if (run == 5) points += 3 else if (run > 5) points++
            }
        }
        for (row in 1 until SIZE) for (column in 1 until SIZE) {
            val now = dark[row][column]
            if (now == dark[row - 1][column] && now == dark[row][column - 1] && now == dark[row - 1][column - 1]) points += 3
        }
        return points + kotlin.math.abs(dark.sumOf { row -> row.count { it } } * 100 / (SIZE * SIZE) - 50) / 5 * 10
    }
}
