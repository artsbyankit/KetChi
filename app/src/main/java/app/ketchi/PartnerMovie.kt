package app.ketchi

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Lets the player read a movie that is only on the partner's phone. With [kept], all of it is also saved here meanwhile, and
 * [onKept] tells when it's whole. [close] it after the player stops.
 */
@UnstableApi
class PartnerMovie(
    party: Party, private val size: Long, private val kept: KeptMovie? = null, private val onKept: () -> Unit = {},
) : DataSource.Factory {
    private var reader = party.movieReader()

    override fun createDataSource(): DataSource = Source()

    /** Where the player is, in pieces. What it needs comes before everything else. */
    @Volatile
    private var needed = 0

    @Volatile
    private var closed = false

    private val finished = CountDownLatch(if (kept == null) 0 else 1)

    init {
        if (kept != null) thread(name = "keep the movie") { keep(kept) }
    }

    /** What comes at [at], or null if it hasn't arrived yet. */
    private fun read(at: Long): ByteArray? {
        val kept = kept ?: return ask(at)
        if (closed) throw InterruptedIOException()
        kept.read(at)?.let {
            needed = (at / KeptMovie.PIECE).toInt() + 1
            return it
        }
        if (kept.isStuck) return ask(at)
        needed = (at / KeptMovie.PIECE).toInt()
        Thread.sleep(20) // it's on its way
        return null
    }

    /** One piece after the other from where the viewer is, and at the end what they skipped. */
    private fun keep(kept: KeptMovie) {
        try {
            while (!closed && !kept.isStuck) {
                val piece = kept.pieces.next(needed) ?: break
                val began = SystemClock.elapsedRealtime()
                val content = ask(piece.toLong() * KeptMovie.PIECE)
                if (content != null) kept.write(piece, content)
                // Without a connection the answer comes at once, and is nothing.
                else if (SystemClock.elapsedRealtime() - began < 50) Thread.sleep(300)
            }
            if (!closed && !kept.isDone && kept.isWhole && kept.finish()) onKept()
        } catch (_: InterruptedIOException) {
            // closed
        } catch (e: IOException) {
            Log.w("KetChi", "the movie isn't kept", e)
        } catch (e: RuntimeException) {
            Log.w("KetChi", "the movie isn't kept", e)
        }
        finished.countDown()
    }

    @Synchronized
    private fun ask(at: Long): ByteArray? {
        if (reader == 0L) throw InterruptedIOException()
        return Native.readMovie(reader, at, 100)
    }

    private var server: MovieServer? = null

    /** Where VLC can get the same movie. */
    @Synchronized
    fun address(): Uri {
        val server = server ?: MovieServer(size, ::read).also { server = it }
        return server.address
    }

    fun close() {
        closed = true
        synchronized(this) {
            server?.close()
            server = null
            if (reader != 0L) Native.closeReader(reader)
            reader = 0
        }
        // The file may only be closed when nothing is being written into it any more.
        if (kept != null) thread(name = "close the kept movie") {
            finished.await()
            kept.close()
        }
    }

    private inner class Source : BaseDataSource(true) {
        private var uri: Uri? = null
        private var at = 0L
        private var left = 0L
        private var part = ByteArray(0)
        private var used = 0

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            uri = dataSpec.uri
            at = dataSpec.position
            left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) size - at else dataSpec.length
            part = ByteArray(0)
            used = 0
            transferStarted(dataSpec)
            return left
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left <= 0L) return C.RESULT_END_OF_INPUT
            while (used == part.size) {
                if (Thread.interrupted()) throw InterruptedIOException()
                part = read(at) ?: continue
                used = 0
            }
            val count = minOf(length.toLong(), left, (part.size - used).toLong()).toInt()
            part.copyInto(buffer, offset, used, used + count)
            used += count
            at += count
            left -= count
            bytesTransferred(count)
            return count
        }

        override fun getUri() = uri

        override fun close() {
            if (uri != null) transferEnded()
            uri = null
        }
    }
}

/** Opens ordinary files as usual, and [PARTNER_SCHEME] addresses from the partner's phone. */
@UnstableApi
class MovieFiles(context: Context, private val partnerMovie: () -> PartnerMovie?) : DataSource.Factory {
    private val files = DefaultDataSource.Factory(context)

    override fun createDataSource(): DataSource = object : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var source: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
        }

        override fun open(dataSpec: DataSpec): Long {
            val factory = if (dataSpec.uri.scheme == PARTNER_SCHEME) partnerMovie() else files
            val opened = factory?.createDataSource() ?: throw IOException("the partner isn't streaming")
            listeners.forEach(opened::addTransferListener)
            source = opened
            return opened.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int) = source!!.read(buffer, offset, length)

        override fun getUri() = source?.uri

        override fun close() {
            source?.close()
            source = null
        }
    }
}

const val PARTNER_SCHEME = "ketchi"
