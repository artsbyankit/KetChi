package app.ketchi

import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Notices when something happens at the partner's, and where their face is. It looks at one tiny
 * picture at a time, twice a second at most, so it hardly uses any power. Nothing is kept.
 */
class Presence(
    private val video: CallVideo,
    /** Hands over how loud the partner is, from 0 to 1. */
    private val listen: ((Double) -> Unit) -> Unit,
    private val lively: (Boolean) -> Unit,
    /** Where the face is in the picture, from 0 to 1. Not called while there is none. */
    private val face: (PointF) -> Unit,
) {
    private val goEasy = Strength.goEasy(video.context)
    private val main = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private var before: IntArray? = null
    private var looks = 0
    private var lastEvent = 0L
    private var running = false
    private var busy = false
    private var askedAt = 0L

    private val look = object : Runnable {
        override fun run() {
            listen { loudness -> if (loudness > LOUD) happened() }
            // While no pictures arrive, don't keep asking for more of them.
            val now = SystemClock.elapsedRealtime()
            if (!busy || now - askedAt > PATIENCE_MS) {
                busy = true
                askedAt = now
                video.nextPicture(WIDTH) { picture -> main.post { if (running) worker.execute { examine(picture) } } }
            }
            lively(SystemClock.elapsedRealtime() - lastEvent < CALM_AFTER_MS)
            main.postDelayed(this, if (goEasy) 2 * EVERY_MS else EVERY_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        busy = false
        before = null
        happened() // begin in colour
        main.post(look)
    }

    fun stop() {
        running = false
        main.removeCallbacks(look)
    }

    fun close() {
        stop()
        worker.shutdown()
    }

    private fun happened() {
        lastEvent = SystemClock.elapsedRealtime()
    }

    private fun examine(picture: Bitmap) {
        // A picture it can't read is no reason to stop the movie.
        val moved = runCatching { hasMoved(picture) }.getOrDefault(false)
        val found = if (looks++ % 2 == 0) runCatching { findFace(picture) }.getOrNull() else null // once a second is enough
        main.post {
            busy = false
            if (!running) return@post
            if (moved) happened()
            if (found != null) face(found)
        }
    }

    /** Compares a grid of brightnesses with the last one. A lamp or the camera adjusting changes all of it alike. */
    private fun hasMoved(picture: Bitmap): Boolean {
        val small = Bitmap.createScaledBitmap(picture, GRID, GRID, true)
        val pixels = IntArray(GRID * GRID)
        small.getPixels(pixels, 0, GRID, 0, 0, GRID, GRID)
        val now = IntArray(pixels.size) { i ->
            val p = pixels[i]
            ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
        }
        val old = before
        before = now
        if (old == null) return false
        val all = now.indices.sumOf { now[it] - old[it] } / now.size
        return now.indices.count { abs(now[it] - old[it] - all) > CHANGE } > now.size * PART
    }

    private fun findFace(picture: Bitmap): PointF? {
        val even = picture.width and 1.inv()
        val plain = Bitmap.createBitmap(picture, 0, 0, even, picture.height).copy(Bitmap.Config.RGB_565, false)
        val faces = arrayOfNulls<FaceDetector.Face>(1)
        if (FaceDetector(even, plain.height, 1).findFaces(plain, faces) == 0) return null
        val middle = PointF()
        faces[0]?.getMidPoint(middle) ?: return null
        return PointF(middle.x / even, middle.y / plain.height)
    }

    private companion object {
        const val EVERY_MS = 500L
        const val PATIENCE_MS = 5_000L
        const val CALM_AFTER_MS = 4_000L
        const val WIDTH = 320
        const val GRID = 24
        const val CHANGE = 14
        const val PART = 0.05
        const val LOUD = 0.12
    }
}
