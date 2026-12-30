package app.ketchi

import android.os.ParcelFileDescriptor
import org.json.JSONArray

enum class Status { CONNECTING, WAITING_FOR_PARTNER, PARTNER_OPENING, DIFFERENT_LENGTHS, TOGETHER, ROOM_FULL }

/** What the player should do now. Null means leave it as it is. */
class Tick(val playing: Boolean?, val seek: Long?, val speed: Float, val status: Status)

/** One visit to a party. Use it from the main thread only. After [leave] it does nothing any more. */
class Party(relayUrl: String, code: String, clientId: String) {
    private var handle = Native.join(relayUrl, code, clientId)

    private val over get() = handle == 0L

    fun opened(duration: Long, position: Long) = if (over) Unit else Native.opened(handle, duration, position)

    fun viewerActed(playing: Boolean, position: Long) = if (over) Unit else Native.viewerActed(handle, playing, position)

    /** Among several people nobody waits for this phone, so it catches up by itself. */
    fun followLoosely(on: Boolean) = if (over) Unit else Native.followLoosely(handle, on)

    /** Pauses or resumes for both at the party's position, which may not be where this player is. */
    fun hold(playing: Boolean) = if (over) Unit else Native.hold(handle, playing)

    fun tick(position: Long, buffering: Boolean): Tick {
        if (over) return Tick(null, null, 1f, Status.CONNECTING)
        val (playing, seek, speed, status) = Native.tick(handle, position, buffering)
        return Tick(
            playing = if (playing < 0) null else playing == 1L,
            seek = if (seek < 0) null else seek,
            speed = speed / 100f,
            status = Status.entries[status.toInt()],
        )
    }

    fun shareSubtitles(extension: String, content: ByteArray) =
        if (over) Unit else Native.shareSubtitles(handle, extension, content)

    /** The path of newly arrived subtitles, saved in [folder]. Null when there is nothing new. */
    fun takeSubtitles(folder: String): String? = if (over) null else Native.takeSubtitles(handle, folder)

    /** Shows the partner a short message. */
    fun say(words: String) = if (over) Unit else Native.say(handle, words)

    /** What the partner just said. Null when there is nothing new. */
    fun takeMessage(): String? = if (over) null else Native.takeMessage(handle)

    /** Keeps a message on both screens until either of them takes it down. */
    fun pin(words: String) = if (over) Unit else Native.pin(handle, words)

    fun unpin() = pin("")

    /** The message on both screens, and whether it's ours. */
    fun pinned(): Pair<String, Boolean>? = (if (over) null else Native.pinned(handle))?.let { it.drop(1) to it.startsWith("+") }

    /** For [Call], which decides what its messages say. */
    fun sendSignal(signal: String) = if (over) Unit else Native.sendSignal(handle, signal)

    fun takeSignals(): List<String> {
        val signals = JSONArray((if (over) null else Native.takeSignals(handle)) ?: return emptyList())
        return List(signals.length(), signals::getString)
    }

    /** A JSON list of the servers that help two phones find each other. */
    fun iceServers(): String = if (over) "[]" else Native.iceServers(handle)

    /** We don't have the movie: ask to stream the partner's. */
    fun askForMovie() = if (over) Unit else Native.askForMovie(handle)

    /** Whether the partner has asked and we haven't answered. */
    fun partnerAsks(): Boolean = if (over) false else Native.partnerAsks(handle)

    /** Lets the partner stream our movie. This takes over [file], a detached file descriptor. */
    fun offerMovie(file: Int, size: Long) =
        if (over) ParcelFileDescriptor.adoptFd(file).close() else Native.offerMovie(handle, file, size)

    /** Whoever is with us in [to] gets the movie that we may stream here. Nothing is kept on this phone. */
    fun offerLighter(folder: String, parts: Int) = if (over) Unit else Native.offerLighter(handle, folder, parts)

    /** Hands it on. */
    fun passMovie(to: Party, size: Long) = if (over || to.over) Unit else Native.passMovie(handle, to.handle, size)

    /** The size of the partner's movie, once they let us stream it. */
    fun offeredSize(): Long? = (if (over) 0 else Native.offeredSize(handle)).takeIf { it > 0 }

    /** For [PartnerMovie], which must close it. */
    fun movieReader(): Long = if (over) 0L else Native.movieReader(handle)

    fun leave() {
        val leaving = handle
        handle = 0
        if (leaving != 0L) Native.leave(leaving)
    }
}
