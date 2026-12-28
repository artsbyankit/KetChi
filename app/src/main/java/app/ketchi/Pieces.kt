package app.ketchi

/** Which pieces of a file are here already, and which one to get next. */
class Pieces(val size: Long, val length: Int, marks: ByteArray? = null) {
    val count = ((size + length - 1) / length).toInt()
    private val here = BooleanArray(count) { marks != null && marks.size == (count + 7) / 8 && marks[it / 8].toInt() shr (it % 8) and 1 == 1 }
    var missing = here.count { !it }
        private set

    @Synchronized
    fun has(piece: Int) = here[piece]

    /** The last one is shorter. */
    fun lengthOf(piece: Int) = minOf(length.toLong(), size - piece.toLong() * length).toInt()

    @Synchronized
    fun mark(piece: Int) {
        if (!here[piece]) missing--
        here[piece] = true
    }

    /** The next one from here on, as the viewer needs it first. Then what they skipped before. Null when all are here. */
    @Synchronized
    fun next(from: Int): Int? {
        for (piece in from.coerceIn(0, count) until count) if (!here[piece]) return piece
        for (piece in 0 until minOf(from, count)) if (!here[piece]) return piece
        return null
    }

    @Synchronized
    fun marks() = ByteArray((count + 7) / 8) { at -> (0 until 8).sumOf { if (here.getOrElse(at * 8 + it) { false }) 1 shl it else 0 }.toByte() }
}
