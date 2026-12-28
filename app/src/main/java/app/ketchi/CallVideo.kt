package app.ketchi

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import kotlin.math.hypot

/** Shows one person of a video call, with rounded corners and over the movie. */
class CallVideo(context: Context, attrs: AttributeSet?) :
    TextureView(context, attrs), TextureView.SurfaceTextureListener, VideoSink {
    @Volatile
    private var renderer: EglRenderer? = null

    init {
        surfaceTextureListener = this
        isOpaque = false
        roundCorners(8f)
    }

    fun open(gl: EglBase.Context) {
        close()
        val new = EglRenderer("call")
        new.init(gl, EglBase.CONFIG_PLAIN, GlRectDrawer())
        if (height > 0) new.setLayoutAspectRatio(width.toFloat() / height)
        surfaceTexture?.let(new::createEglSurface)
        renderer = new
    }

    fun close() {
        renderer?.release()
        renderer = null
    }

    /** The picture's width compared to its height. */
    @Volatile
    var shape = 16f / 9
        private set
    var onShape = {}

    @Volatile
    private var pictureWidth = 1280

    /** Hands over the next picture, as wide as the video or [width]. That never happens while the camera is off. */
    fun nextPicture(width: Int? = null, taken: (Bitmap) -> Unit) {
        renderer?.addFrameListener({ taken(it) }, if (width == null) 1f else minOf(1f, width.toFloat() / pictureWidth))
    }

    override fun onFrame(frame: VideoFrame) {
        pictureWidth = frame.rotatedWidth
        val new = frame.rotatedWidth.toFloat() / frame.rotatedHeight
        if (abs(new - shape) > 0.01f) {
            shape = new
            post { onShape() }
        }
        renderer?.onFrame(frame)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        renderer?.createEglSurface(surface)
        onSurfaceTextureSizeChanged(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (height > 0) renderer?.setLayoutAspectRatio(width.toFloat() / height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val renderer = renderer ?: return true
        val released = CountDownLatch(1)
        renderer.releaseEglSurface(released::countDown)
        released.await()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
}

fun View.roundCorners(radius: Float) {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) =
            outline.setRoundRect(0, 0, view.width, view.height, radius * view.resources.displayMetrics.density)
    }
    clipToOutline = true
}

/**
 * The call's place on the screen. During a movie the partner is a soft picture with faded edges in
 * the black bars: the bars are at the back, then the partner, then the movie. Drag it to another
 * place, or tap it to talk. When it is [full], both people get an equal part of the screen, and
 * tapping one makes that one big. Double-tap it anywhere to keep the moment.
 */
class CallTile(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private enum class Big { NOBODY, THEM, US }

    /** Which side of the soft picture disappears behind the movie. */
    private enum class Cut { NONE, LEFT, TOP, RIGHT, BOTTOM }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val dp = resources.displayMetrics.density
    private val theirs by lazy { findViewById<CallVideo>(R.id.partnerVideo) }
    private val status by lazy { findViewById<View>(R.id.callStatus) }
    private val ours by lazy { findViewById<CallVideo>(R.id.ownVideo) }
    private var fromX = 0f
    private var fromY = 0f
    private var dragging = false
    private var big = Big.NOBODY
    private var tapX = 0f
    private var tapY = 0f
    var onDoubleTap = {}
    var onFullTap = {}
    var onSoftTap = {}

    /** How far the movie went aside to make room. */
    var onMovieMoved = { _: Float -> }

    /** Whether our own camera is on. Otherwise the partner gets all the space. */
    var weAreSeen = true
        set(value) {
            if (field == value) return
            field = value
            if (full) rearrange()
        }

    /** They show their phone's screen: large, and all of it. */
    var theyShare = false
        set(value) {
            if (field == value) return
            field = value
            if (full) rearrange()
        }

    /** The movie's picture. It moves aside a little when that gives the partner more room. */
    var movie: View? = null
        set(value) {
            field = value
            value?.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (r - l != or - ol || b - t != ob - ot) post { settle(false) }
            }
            theirs.onShape = { placePartner() }
        }

    // Where the viewer likes it: on the far side or not, and how far along that side, from 0 to 1.
    // They begin on the side where the phone's language ends a line.
    private val fromRight = resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL
    private var farSide = !fromRight
    private var along = 0.5f

    /** The messages are open at the end of the screen, so the partner sits on the other side meanwhile. */
    var wordsBeside = false
        set(value) {
            if (field == value) return
            field = value
            settle()
        }
    private val onFarSide get() = if (wordsBeside && sideways) fromRight else farSide
    private var sideways = true
    private var freeX = if (fromRight) 0.04f else 0.96f
    private var freeY = 0.12f

    // The soft picture
    private var cut = Cut.NONE
    private var behind = false
    private val fade = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var fades = emptyMap<Cut, Bitmap>()
    private val tint = Paint()
    private var color = 1f
        set(value) {
            field = value
            tint.colorFilter = filterFor(value)
        }
    private var coloring: ValueAnimator? = null
    private var lively = true

    // Where the partner's face is, and where the picture is heading
    private val face = PointF(0.5f, 0.42f)
    private val usual = PointF(0.5f, 0.42f)
    private var panning: ValueAnimator? = null

    var full = false
        set(value) {
            if (field == value) return
            field = value
            dragging = false
            TransitionManager.beginDelayedTransition(parent as ViewGroup, movement())
            big = Big.NOBODY
            panning?.cancel()
            animate().cancel()
            if (value) {
                translationX = 0f
                translationY = 0f
                translationZ = 1f
                alpha = 1f
                theirs.translationX = 0f
                theirs.translationY = 0f
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                setBackgroundResource(R.drawable.faces_back)
            } else {
                settle(false)
            }
            for (person in listOf(theirs, ours)) person.roundCorners(if (value) 20f else 0f)
            order()
        }

    private val taps = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                tapX = event.x
                tapY = event.y
                return performClick()
            }

            override fun onDoubleTap(event: MotionEvent): Boolean {
                onDoubleTap()
                return true
            }
        },
    )

    init {
        isClickable = true
        outlineProvider = null // it has no edges, so no shadow either
    }

    // ---- The soft picture during the movie ----

    /** Finds the best place for the partner, and moves the movie aside for it. */
    @SuppressLint("RtlHardcoded") // the place is counted from the left in every language
    fun settle(smoothly: Boolean = true) {
        if (dragging && visibility == VISIBLE && !full) return // it settles when the finger lets go
        val movie = movie ?: return
        val parent = parent as? View ?: return
        val (width, height) = parent.width to parent.height
        if (width == 0 || movie.width == 0) return
        if (visibility != VISIBLE || full) return moveMovie(0f, 0f, smoothly && !full)
        val spareX = width - movie.width
        val spareY = height - movie.height
        background = null
        behind = maxOf(spareX, spareY) >= LEAST_ROOM * dp
        sideways = spareX >= spareY
        val w: Float
        val h: Float
        val x: Float
        val y: Float
        if (!behind) {
            // The movie fills the screen, so the partner is in front of it, and see-through.
            w = 168 * dp
            h = 118 * dp
            x = (if (wordsBeside && width > height) (if (fromRight) 0.96f else 0.04f) else freeX) * (width - w)
            y = (freeY * (height - h)).coerceIn(CONTROLS * dp, maxOf(CONTROLS * dp, height - h - CONTROLS * dp)) // clear of the buttons
            cut = Cut.NONE
            moveMovie(0f, 0f, smoothly)
        } else if (spareX >= spareY) {
            val bar = maxOf(minOf(spareX * MOST_OF_ROOM, WIDEST * dp), spareX / 2f)
            w = bar * (1 + UNDER_MOVIE) // all of the space up to the edge of the screen
            h = minOf(w * 1.25f, height * 0.62f)
            x = if (onFarSide) width - bar - w * UNDER_MOVIE / (1 + UNDER_MOVIE) else bar - w / (1 + UNDER_MOVIE)
            y = along * (height - h)
            cut = if (onFarSide) Cut.LEFT else Cut.RIGHT
            moveMovie((bar - spareX / 2f) * if (onFarSide) -1 else 1, 0f, smoothly)
        } else {
            val bar = maxOf(minOf(spareY * MOST_OF_ROOM, WIDEST * dp), spareY / 2f)
            h = bar * (1 + UNDER_MOVIE)
            w = minOf(h * 1.5f, width * 0.62f)
            x = along * (width - w)
            y = if (farSide) height - bar - h * UNDER_MOVIE / (1 + UNDER_MOVIE) else bar - h / (1 + UNDER_MOVIE)
            cut = if (farSide) Cut.TOP else Cut.BOTTOM
            moveMovie(0f, (bar - spareY / 2f) * if (farSide) -1 else 1, smoothly)
        }
        layoutParams = LayoutParams(w.toInt(), h.toInt(), Gravity.TOP or Gravity.LEFT)
        translationZ = if (behind) 0f else 1f
        animate().cancel()
        val see = if (behind) 1f else seeThrough()
        if (smoothly) {
            animate().translationX(x).translationY(y).alpha(see).setDuration(MOVE_MS).setInterpolator(DecelerateInterpolator(2f))
        } else {
            translationX = x
            translationY = y
            alpha = see
        }
        invalidate()
    }

    private fun moveMovie(x: Float, y: Float, smoothly: Boolean) {
        val movie = movie ?: return
        movie.animate().cancel()
        if (smoothly) {
            movie.animate().translationX(x).translationY(y).setDuration(MOVE_MS).setInterpolator(DecelerateInterpolator(2f))
        } else {
            movie.translationX = x
            movie.translationY = y
        }
        onMovieMoved(x)
    }

    private fun seeThrough() = if (lively) 0.85f else 0.5f

    /** In colour while something happens at the partner's; otherwise black and white, so it doesn't distract. */
    fun showLively(value: Boolean) {
        if (lively == value) return
        lively = value
        coloring?.cancel()
        coloring = ValueAnimator.ofFloat(color, if (value) 1f else 0f).setDuration(if (value) 450 else 1_600).apply {
            addUpdateListener {
                color = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        if (!full && !behind && !dragging) animate().alpha(seeThrough()).setDuration(900)
    }

    /** Follows the partner's face slowly, and not at all for small movements. */
    fun showFace(seen: PointF) {
        // The middle of where it has lately been, so someone who sways or nods stays in the center.
        usual.set(usual.x + (seen.x - usual.x) * 0.3f, usual.y + (seen.y - usual.y) * 0.3f)
        val at = PointF(usual.x, usual.y)
        if (hypot(at.x - face.x, at.y - face.y) < STILL) return
        val (fromX, fromY) = face.x to face.y
        panning?.cancel()
        panning = ValueAnimator.ofFloat(0f, 1f).setDuration(1_400).apply {
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val part = it.animatedValue as Float
                face.set(fromX + (at.x - fromX) * part, fromY + (at.y - fromY) * part)
                placePartner()
            }
            start()
        }
    }

    /** The picture is larger than the window, so it can move until the face is in the middle. */
    private fun placePartner() {
        if (full || width == 0) return
        var w = width * ZOOM
        var h = w / theirs.shape
        if (h < height * ZOOM) {
            h = height * ZOOM
            w = h * theirs.shape
        }
        if (theirs.width != w.toInt() || theirs.height != h.toInt()) {
            theirs.measureAs(w.toInt(), h.toInt())
            theirs.layout(0, 0, w.toInt(), h.toInt())
        }
        // The part behind the movie doesn't count.
        val middleX = width * when (cut) { Cut.LEFT -> 0.5f + UNDER_MOVIE / 2; Cut.RIGHT -> 0.5f - UNDER_MOVIE / 2; else -> 0.5f }
        theirs.translationX = (middleX - face.x * w).coerceIn(width - w, 0f)
        theirs.translationY = (height * 0.45f - face.y * h).coerceIn(height - h, 0f)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (full) return super.dispatchDraw(canvas)
        whole.set(0f, 0f, width.toFloat(), height.toFloat())
        val layer = canvas.saveLayer(whole, tint)
        super.dispatchDraw(canvas)
        canvas.drawBitmap(fadeFor(if (dragging) Cut.NONE else cut), null, whole, fade)
        canvas.restoreToCount(layer)
    }

    private val whole = RectF()

    /** From black and white and a little darker, at 0, to the picture as it is. */
    private fun filterFor(color: Float): ColorMatrixColorFilter? {
        if (color == 1f) return null
        val gray = ColorMatrix().apply { setSaturation(color) }
        val light = 0.7f + 0.3f * color
        gray.postConcat(ColorMatrix().apply { setScale(light, light, light, 1f) })
        return ColorMatrixColorFilter(gray)
    }

    /** Solid in the middle and gone at the edges, except where the movie covers it. */
    private fun fadeFor(cut: Cut): Bitmap = fades[cut] ?: run {
        val size = 96
        // Towards the edge of the screen it fades later, so the face gets the space and sits in its middle.
        fun edge(at: Float, outer: Boolean = false) = (at / if (outer) FADE_OUTER else FADE).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        val pixels = IntArray(size * size) { i ->
            val x = (i % size) / (size - 1f)
            val y = (i / size) / (size - 1f)
            val left = if (cut == Cut.LEFT) 1f else edge(x, cut == Cut.RIGHT)
            val right = if (cut == Cut.RIGHT) 1f else edge(1 - x, cut == Cut.LEFT)
            val top = if (cut == Cut.TOP) 1f else edge(y, cut == Cut.BOTTOM)
            val bottom = if (cut == Cut.BOTTOM) 1f else edge(1 - y, cut == Cut.TOP)
            (left * right * top * bottom * 255).toInt() shl 24
        }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).also { fades = fades + (cut to it) }
    }

    // ---- Both people on the full screen ----

    private fun movement() = ChangeBounds().setDuration(420).setInterpolator(DecelerateInterpolator(2f))

    private fun rearrange() {
        TransitionManager.beginDelayedTransition(this, movement())
        order()
        requestLayout()
    }

    /** Whoever is small is in front. */
    private fun order() {
        val theyAreInFront = full && big == Big.US
        theirs.translationZ = if (theyAreInFront) 1f else 0f
        status.translationZ = if (theyAreInFront) 2f else 0f
    }

    /** Where they and we go: side by side, or above each other on a phone held upright. */
    private fun tiles(): Pair<Rect, Rect> {
        val gap = (8 * dp).toInt()
        val all = Rect(gap, gap, width - gap, height - gap)
        if (theyShare) {
            val wide = minOf(all.width(), (all.height() * theirs.shape).toInt())
            val tall = minOf(all.height(), (all.width() / theirs.shape).toInt())
            val screen = Rect(0, 0, wide, tall).apply { offset(all.centerX() - wide / 2, all.centerY() - tall / 2) }
            return screen to Rect()
        }
        if (!weAreSeen) return all to Rect()
        if (big != Big.NOBODY) {
            val long = (maxOf(width, height) * 0.24f).toInt()
            val short = long * 3 / 4
            val (w, h) = if (width > height) long to short else short to long
            val corner = Rect(all.right - gap - w, all.top + gap, all.right - gap, all.top + gap + h)
            return if (big == Big.THEM) all to corner else corner to all
        }
        return if (width > height) {
            val half = (all.width() - gap) / 2
            Rect(all.left, all.top, all.left + half, all.bottom) to Rect(all.right - half, all.top, all.right, all.bottom)
        } else {
            val half = (all.height() - gap) / 2
            Rect(all.left, all.top, all.right, all.top + half) to Rect(all.left, all.bottom - half, all.right, all.bottom)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val (them, us) = if (full) tiles() else Rect(0, 0, width, height) to Rect(0, 0, 2, 2) // 2: too small to see, but still on for photos
        ours.fill(us)
        val x = them.centerX() - status.measuredWidth / 2
        val y = them.centerY() - status.measuredHeight / 2
        status.layout(x, y, x + status.measuredWidth, y + status.measuredHeight)
        if (full) theirs.fill(them) else placePartner()
    }

    private fun View.measureAs(width: Int, height: Int) = measure(
        MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
    )

    private fun View.fill(place: Rect) {
        measureAs(place.width(), place.height())
        layout(place.left, place.top, place.right, place.bottom)
    }

    // ---- Touch ----

    /** Whether a finger at this place of the screen is on the part that the movie doesn't cover. */
    fun isTouched(x: Float, y: Float): Boolean {
        if (visibility != VISIBLE || full || !behind) return false
        val movie = movie ?: return false
        val onMovie = x in movie.x..movie.x + movie.width && y in movie.y..movie.y + movie.height
        return !onMovie && x in this.x..this.x + width && y in this.y..this.y + height
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        taps.onTouchEvent(event)
        if (full) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fromX = event.rawX - translationX
                fromY = event.rawY - translationY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val x = event.rawX - fromX
                val y = event.rawY - fromY
                if (!dragging && (abs(x - translationX) > slop || abs(y - translationY) > slop)) {
                    dragging = true
                    animate().cancel()
                    translationZ = 1f // in front of the movie while it's being moved
                    alpha = 0.9f
                    invalidate()
                }
                if (dragging) {
                    val parent = parent as View
                    translationX = x.coerceIn(0f, (parent.width - width).toFloat())
                    translationY = y.coerceIn(0f, (parent.height - height).toFloat())
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) drop()
        }
        return true
    }

    private fun drop() {
        dragging = false
        val parent = parent as View
        val movie = movie ?: return
        val acrossX = translationX / (parent.width - width).coerceAtLeast(1)
        val acrossY = translationY / (parent.height - height).coerceAtLeast(1)
        if (!behind) {
            freeX = acrossX
            freeY = acrossY
        } else if (parent.width - movie.width >= parent.height - movie.height) {
            farSide = acrossX > 0.5f
            along = acrossY
        } else {
            farSide = acrossY > 0.5f
            along = acrossX
        }
        settle()
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!full) {
            onSoftTap()
            return true
        }
        onFullTap()
        if (!weAreSeen) return true
        val (them, us) = tiles()
        val inThem = them.contains(tapX.toInt(), tapY.toInt())
        val tapped = when {
            big == Big.US && inThem -> Big.THEM // the small one is in front
            us.contains(tapX.toInt(), tapY.toInt()) -> Big.US
            inThem -> Big.THEM
            else -> return true
        }
        big = if (tapped == big) Big.NOBODY else tapped
        rearrange()
        return true
    }

    private companion object {
        /** With less room than this, a face would be too small to see. In dp. */
        const val LEAST_ROOM = 110
        const val WIDEST = 210
        const val CONTROLS = 72
        const val MOST_OF_ROOM = 0.86f
        const val UNDER_MOVIE = 0.1f
        const val FADE = 0.3f
        const val FADE_OUTER = 0.14f
        const val ZOOM = 1.12f
        const val STILL = 0.035f
        const val MOVE_MS = 380L
    }
}
