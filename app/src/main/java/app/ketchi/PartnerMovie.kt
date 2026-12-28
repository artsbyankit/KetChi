package app.ketchi

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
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

    // How fast it comes, over the last few seconds of asking for it.
    private var counted = 0L
    private var countedMs = 0L

    /** In bits a second, or null while it's too early to say. */
    val speed: Long?
        @Synchronized get() = if (countedMs < MEASURE_MS) null else counted * 8_000 / countedMs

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
        val began = SystemClock.elapsedRealtime()
        return Native.readMovie(reader, at, 100).also {
            counted += it?.size ?: 0
            countedMs += SystemClock.elapsedRealtime() - began
            if (countedMs > 2 * MEASURE_MS) {
                counted /= 2
                countedMs /= 2
            }
        }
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
            val (begin, size) = whole(dataSpec.uri)
            at = begin + dataSpec.position
            left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) size - dataSpec.position else dataSpec.length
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

        /** Where it begins and how long it is. A part of a smaller copy says its length first, see rust/android. */
        private fun whole(uri: Uri): Pair<Long, Long> {
            val number = uri.getQueryParameter(PART)?.toLongOrNull() ?: return 0L to size
            val begin = number * PART_SLOT
            while (true) {
                if (Thread.interrupted()) throw InterruptedIOException()
                val head = read(begin) ?: continue
                if (head.size < 8) throw IOException("no length")
                val length = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong()
                if (length !in 1..PART_SLOT) throw IOException("no such length")
                return begin + 8 to length
            }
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

/** The parts of a smaller copy, one after the other, as one movie. */
@UnstableApi
fun partsOf(movie: Uri, duration: Long, parts: Int, files: DataSource.Factory): MediaSource {
    val sources = ConcatenatingMediaSource2.Builder().setMediaSourceFactory(DefaultMediaSourceFactory(files))
        .setMediaItem(MediaItem.fromUri(movie))
    for (part in 0 until parts) {
        val from = part * PART_MS
        val item = MediaItem.fromUri(movie.buildUpon().appendQueryParameter(PART, part.toString()).build())
        sources.add(item, (duration - from).coerceIn(1, PART_MS))
    }
    return sources.build()
}

/** How much of the movie is in one part. */
const val PART_MS = 15_000L
private const val PART = "part"
private const val PART_SLOT = 64L * 1024 * 1024 // as in rust/android
private const val MEASURE_MS = 8_000L
const val PARTNER_SCHEME = "ketchi"
