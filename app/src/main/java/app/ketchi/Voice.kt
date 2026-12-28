package app.ketchi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.io.File
import java.io.IOException
import kotlin.math.sqrt

/** Records while the button is held, for half a minute at most. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var began = 0L
    private val main = Handler(Looper.getMainLooper())
    private val heard = mutableListOf<Int>()

    /** Called often while recording, with the time and how loud it is from 0 to 1. */
    var onSound = { _: Long, _: Float -> }
    var onFull = {}
    val isRecording get() = recorder != null

    fun start(): Boolean {
        val target = File(context.cacheDir, "voice.ogg")
        @Suppress("DEPRECATION") // the new way needs Android 12
        val new = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        try {
            new.setAudioSource(MediaRecorder.AudioSource.MIC)
            new.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            new.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            new.setAudioChannels(1)
            new.setAudioSamplingRate(48_000)
            new.setAudioEncodingBitRate(28_000)
            new.setOutputFile(target.path)
            new.prepare()
            new.start()
        } catch (_: IOException) {
            new.release()
            return false
        } catch (_: RuntimeException) {
            new.release() // another app has the microphone
            return false
        }
        recorder = new
        file = target
        heard.clear()
        began = SystemClock.elapsedRealtime()
        main.post(listen)
        return true
    }

    private val listen = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime() - began
            val loud = sqrt((recorder ?: return).maxAmplitude / 32_767f)
            heard += (loud * 9).toInt().coerceIn(0, 9)
            onSound(now, loud)
            if (now >= MOST_MS) onFull() else main.postDelayed(this, 80)
        }
    }

    /** The recording, or null if it was too short or went wrong. */
    fun stop(): Pair<File, VoiceShape>? {
        val old = recorder ?: return null
        val millis = SystemClock.elapsedRealtime() - began
        recorder = null
        main.removeCallbacks(listen)
        val fine = try {
            old.stop()
            true
        } catch (_: RuntimeException) {
            false // nothing was recorded yet
        }
        old.release()
        if (!fine || millis < LEAST_MS) return null
        val levels = (0 until VoiceShape.BARS).joinToString("") { bar ->
            val from = bar * heard.size / VoiceShape.BARS
            val to = maxOf(from + 1, (bar + 1) * heard.size / VoiceShape.BARS)
            (heard.subList(from, minOf(to, heard.size)).maxOrNull() ?: 0).toString()
        }
        return (file ?: return null) to VoiceShape(millis.toInt(), levels)
    }

    private companion object {
        const val MOST_MS = 30_000L
        const val LEAST_MS = 600L
    }
}

/** Plays one voice message at a time. */
object VoicePlayer {
    private var player: MediaPlayer? = null
    var playing: File? = null
        private set

    /** The movie gets quieter meanwhile. */
    var onSpeaking = { _: Boolean -> }

    /** From 0 to 1. */
    val part: Float
        get() = player?.let { if (it.duration > 0) it.currentPosition / it.duration.toFloat() else 0f } ?: 0f

    fun toggle(file: File) {
        val same = playing == file
        stop()
        if (same || !file.isFile) return
        val new = MediaPlayer()
        try {
            new.setAudioAttributes(AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            new.setDataSource(file.path)
            new.setOnCompletionListener { stop() }
            new.prepare()
            new.start()
        } catch (_: IOException) {
            return new.release()
        }
        player = new
        playing = file
        onSpeaking(true)
    }

    fun stop() {
        if (player == null) return
        player?.release()
        player = null
        playing = null
        onSpeaking(false)
    }
}

/** A voice message in the chat: play, its bars, and how long it is. */
@SuppressLint("ViewConstructor") // only made here
class VoiceView(context: Context, private val file: File, private val shape: VoiceShape, ours: Boolean, dark: Boolean) : View(context) {
    private val dp = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (ours || !dark) R.color.on_pastel else R.color.white)
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * dp
        textSize = 12 * resources.displayMetrics.scaledDensityCompat
    }
    private val sign = context.getDrawable(R.drawable.play)!!.mutate()
    private val pause = context.getDrawable(R.drawable.pause)!!.mutate()
    private val side = if (ours) 0f else Bubble.TAIL * dp

    init {
        background = Bubble(dp, if (ours) context.getColor(R.color.heart) else Bubble.theirs(dark), ours, context.getDrawable(R.drawable.heart))
        contentDescription = resources.getString(R.string.voice_message, shape.millis / 1000)
        sign.setTint(ink.color)
        pause.setTint(ink.color)
        setOnClickListener {
            VoicePlayer.toggle(file)
            invalidate()
        }
    }

    override fun onMeasure(width: Int, height: Int) = setMeasuredDimension(((196 + Bubble.TAIL) * dp).toInt(), (42 * dp).toInt())

    override fun onDraw(canvas: Canvas) {
        val plays = VoicePlayer.playing == file
        val icon = if (plays) pause else sign
        val middle = height / 2f
        val half = (10 * dp).toInt()
        val x = (side + 22 * dp).toInt()
        icon.setBounds(x - half, middle.toInt() - half, x + half, middle.toInt() + half)
        icon.draw(canvas)
        val part = if (plays) VoicePlayer.part else 0f
        shape.levels.forEachIndexed { index, level ->
            val tall = (3 + (level - '0') * 1.5f) * dp / 2
            ink.alpha = if (plays && index > part * shape.levels.length) 110 else 255
            val at = side + (42 + index * 4.4f) * dp
            canvas.drawLine(at, middle - tall, at, middle + tall, ink)
        }
        ink.alpha = 200
        val seconds = if (plays) ((1 - part) * shape.millis / 1000).toInt() else (shape.millis + 500) / 1000
        canvas.drawText("0:%02d".format(seconds), side + 162 * dp, middle + 4 * dp, ink)
        if (plays) postInvalidateOnAnimation()
    }
}

private val android.util.DisplayMetrics.scaledDensityCompat
    get() = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 1f, this)
