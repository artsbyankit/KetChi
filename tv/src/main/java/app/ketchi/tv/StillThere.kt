package app.ketchi.tv

/**
 * Notices when the viewer has probably fallen asleep. After a long time without a press it is time to ask, and without an
 * answer to pause. All times are in milliseconds; [now] can be any clock that only goes forward.
 */
class StillThere(private val askAfter: Long = 90 * 60_000L, private val waitFor: Long = 90_000L) {
    enum class Step { NOTHING, ASK, PAUSE }

    private var lastSign = 0L
    private var askedAt: Long? = null

    val isAsking get() = askedAt != null

    /** The viewer did something. Returns whether it only answered the question, and should do nothing else. */
    fun sign(now: Long): Boolean {
        lastSign = now
        return (askedAt != null).also { askedAt = null }
    }

    /** Call it again and again. [left] is how much of the movie remains. */
    fun check(now: Long, playing: Boolean, left: Long): Step {
        if (!playing) {
            sign(now) // the time begins again when the movie goes on
            return Step.NOTHING
        }
        val asked = askedAt
        if (asked != null) {
            if (now - asked < waitFor) return Step.NOTHING
            sign(now)
            return Step.PAUSE
        }
        if (now - lastSign < askAfter || left < LAST_PART_MS) return Step.NOTHING
        askedAt = now
        return Step.ASK
    }

    private companion object {
        const val LAST_PART_MS = 10 * 60_000L
    }
}
