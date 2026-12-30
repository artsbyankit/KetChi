package app.ketchi

import android.content.Context

/** Implemented in Rust, in rust/android/src/lib.rs. */
internal object Native {
    init {
        System.loadLibrary("ketchi_android")
    }

    external fun join(relayUrl: String, code: String, clientId: String): Long
    external fun opened(party: Long, duration: Long, position: Long)
    external fun viewerActed(party: Long, playing: Boolean, position: Long)
    external fun hold(party: Long, playing: Boolean)
    external fun tick(party: Long, position: Long, buffering: Boolean): LongArray
    external fun shareSubtitles(party: Long, extension: String, content: ByteArray)
    external fun takeSubtitles(party: Long, folder: String): String?
    external fun leave(party: Long)

    external fun say(party: Long, words: String)
    external fun takeMessage(party: Long): String?
    external fun pin(party: Long, words: String)
    external fun pinned(party: Long): String?
    external fun sendSignal(party: Long, signal: String)
    external fun takeSignals(party: Long): String?
    external fun iceServers(party: Long): String
    external fun askForMovie(party: Long)
    external fun partnerAsks(party: Long): Boolean
    external fun offerMovie(party: Long, file: Int, size: Long)
    external fun offerLighter(party: Long, folder: String, parts: Int)
    external fun passMovie(from: Long, to: Long, size: Long)
    external fun offeredSize(party: Long): Long
    external fun movieReader(party: Long): Long
    external fun readMovie(reader: Long, at: Long, waitMs: Long): ByteArray?
    external fun closeReader(reader: Long)

    external fun followLoosely(party: Long, on: Boolean)

    // Several people, see Group.kt
    external fun circle(clientId: String): Long
    external fun seat(circle: Long, id: Long, name: String, relayUrl: String, code: String): Boolean
    external fun unseat(circle: Long, id: Long)
    external fun openedInCircle(circle: Long, duration: Long, position: Long)
    external fun tickCircle(circle: Long, playing: Boolean, position: Long, buffering: Boolean): LongArray
    external fun offerToCircle(circle: Long, file: Int, size: Long)
    external fun shareSubtitlesInCircle(circle: Long, extension: String, content: ByteArray)
    external fun sendToCircle(circle: Long, id: Long, signal: String)
    external fun takeFromCircle(circle: Long): String?
    external fun leaveCircle(circle: Long)

    external fun qualityChooser(): Long
    external fun chooseQuality(chooser: Long, available: Int, strained: Boolean): IntArray
    external fun closeChooser(chooser: Long)

    external fun talk(): Long
    external fun hear(talk: Long, ours: Double, theirs: Double): Boolean
    external fun closeTalk(talk: Long)

    external fun startLink(context: Context, folder: String): Long
    external fun linkState(link: Long): String?
    external fun linkId(link: Long): String?
    external fun linkTrust(link: Long, id: String, room: String, hosts: Boolean): Boolean
    external fun linkDo(link: Long, what: Int, code: String)

    external fun fingerprint(file: Int): String?
    external fun chapters(file: Int): String?
    external fun gaps(file: Int): String?
    external fun updatePlan(relayUrl: String, code: String, clientId: String, update: String): String?
    external fun sendMail(relayUrl: String, code: String, clientId: String, letter: String): Int
    external fun receiveMail(relayUrl: String, code: String, clientId: String, after: Long): String?
    external fun pickSubtitles(movie: String, files: Array<String>): Int
}
