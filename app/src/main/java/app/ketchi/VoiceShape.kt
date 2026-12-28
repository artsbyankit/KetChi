package app.ketchi

/** How long a voice message is, and how loud along the way: one digit for each of its bars. */
class VoiceShape(val millis: Int, val levels: String) {
    override fun toString() = "$millis:$levels"

    companion object {
        const val BARS = 26

        fun of(text: String): VoiceShape? {
            val millis = text.substringBefore(':').toIntOrNull() ?: return null
            return VoiceShape(millis, text.substringAfter(':', "").filter(Char::isDigit).take(BARS))
        }
    }
}
