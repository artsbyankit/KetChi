package app.ketchi

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Rect
import android.text.InputType
import android.text.format.DateUtils
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.widget.addTextChangedListener
import java.io.File

/** What the two of them write to each other, beside the movie, which goes on meanwhile. */
class ChatPanel(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs), Motion.Still {
    private val dp = resources.displayMetrics.density
    private val lines by lazy { findViewById<LinearLayout>(R.id.chatLines) }
    private val scroll by lazy { findViewById<ScrollView>(R.id.chatScroll) }
    private val quick by lazy { findViewById<LinearLayout>(R.id.chatQuick) }
    private val chips by lazy { findViewById<LinearLayout>(R.id.chatChips) }
    private val field by lazy { findViewById<EditText>(R.id.chatField) }
    private val note by lazy { findViewById<TextView>(R.id.chatNote) }

    var onSend = { _: String -> }
    var onPin = { _: String -> }
    var onReact = { _: Reaction -> }
    var onTyping = {}
    var onPen = {}
    var onSecret = {}
    private var pen: View? = null
    private var secret: View? = null
    var onLove = { _: ChatLine -> }
    var voiceFile = { _: String -> File("") }

    /** The microphone is held, or let go. */
    var onHold = {}
    var onRelease = {}

    /** Not during a call, which has the microphone. */
    var canSpeak = true
        set(value) {
            field = value
            chooseButton()
        }

    /** The microphone while there is nothing to send. */
    private fun chooseButton() {
        val speak = canSpeak && field.text.isBlank()
        findViewById<View>(R.id.chatMic).visibility = if (speak) VISIBLE else GONE
        findViewById<View>(R.id.chatSend).visibility = if (speak) GONE else VISIBLE
    }

    /** While recording, the field shows how long. */
    fun showRecording(millis: Long?, loud: Float = 0f) {
        val mic = findViewById<View>(R.id.chatMic)
        if (millis == null) {
            field.setHint(hint)
            mic.animate().scaleX(1f).scaleY(1f).setDuration(300).interpolator = Motion.SPRING
            return
        }
        stayAWhile()
        field.hint = resources.getString(R.string.voice_recording, millis / 1000)
        mic.animate().scaleX(1.15f + loud * 0.6f).scaleY(1.15f + loud * 0.6f).setDuration(80).interpolator = Motion.GLIDE
    }

    @SuppressLint("ClickableViewAccessibility") // a click records and sends, for screen readers
    private fun prepareMic() {
        val mic = findViewById<View>(R.id.chatMic)
        var held = false
        mic.setOnClickListener {
            if (held) onRelease() else onHold()
            held = !held
        }
        mic.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> onHold()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onRelease()
            }
            true
        }
        chooseButton()
    }
    var onLeave = {}

    /** What the movie has to leave free at its right and bottom. */
    var onStrip = { _: Rect -> }
    val isOpen get() = visibility == VISIBLE

    override fun onFinishInflate() {
        super.onFinishInflate()
        isClickable = true // so taps don't reach the movie behind
        findViewById<View>(R.id.chatClose).setOnClickListener { close() }
        findViewById<View>(R.id.chatSend).setOnClickListener { take(onSend) }
        findViewById<View>(R.id.chatPin).setOnClickListener { take(onPin) }
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        // Otherwise the keyboard covers the whole movie on a phone held sideways.
        field.imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        field.setOnEditorActionListener { _, action, key ->
            val enter = key?.keyCode == KeyEvent.KEYCODE_ENTER && key.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_SEND || enter) take(onSend)
            true
        }
        for (reaction in Reaction.entries) {
            val sign = Contents.sign(context, reaction)
            sign.setOnClickListener {
                Motion.beat(sign, 1.5f)
                onReact(reaction)
            }
            quick.addView(sign, LayoutParams((44 * dp).toInt(), LayoutParams.MATCH_PARENT))
        }
        val pen = ImageView(context).apply {
            setImageResource(R.drawable.pen)
            scaleType = ImageView.ScaleType.CENTER
            setBackgroundResource(R.drawable.round_ripple)
            contentDescription = resources.getString(R.string.draw)
            setOnClickListener { onPen() }
        }
        this.pen = pen
        quick.addView(pen, LayoutParams((44 * dp).toInt(), LayoutParams.MATCH_PARENT))
        val secret = ImageView(context).apply {
            setImageResource(R.drawable.secret)
            scaleType = ImageView.ScaleType.CENTER
            setBackgroundResource(R.drawable.round_ripple)
            contentDescription = resources.getString(R.string.secret_title)
            setOnClickListener { onSecret() }
        }
        this.secret = secret // first, as further right it would be out of sight
        quick.addView(secret, 0, LayoutParams((44 * dp).toInt(), LayoutParams.MATCH_PARENT))
        for (words in resources.getStringArray(R.array.say)) {
            val chip = TextView(context).apply {
                text = words
                textSize = 14f
                setBackgroundResource(R.drawable.chat_field)
                setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
                gravity = Gravity.CENTER
                setOnClickListener { onSend(words) }
            }
            chips.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, (36 * dp).toInt()).apply { marginStart = (6 * dp).toInt() })
        }
        val send = findViewById<View>(R.id.chatSend)
        var empty = true
        send.alpha = 0.45f
        field.addTextChangedListener(afterTextChanged = {
            if (!it.isNullOrBlank()) onTyping()
            if (empty != it.isNullOrBlank()) {
                empty = !empty
                chooseButton()
                send.alpha = if (empty) 0.45f else 1f
                Motion.beat(send, if (empty) 0.85f else 1.2f)
            }
        })
        prepareMic()
        Motion.giveLife(this)
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            edges = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            if (!overMovie) edges = Insets.max(edges, insets.getInsets(WindowInsetsCompat.Type.systemBars()))
            if (isOpen) fit()
            stayAWhile()
            insets
        }
    }

    private var overMovie = true
    private var hint = R.string.say_hint
    private var keyboard = 0
    private var edges = Insets.NONE

    val isWriting get() = isOpen && keyboard > 0

    /** Over a movie it opens at the end of the screen, right below its button. */
    fun open(before: List<ChatLine>, overMovie: Boolean, toAll: Boolean = false) {
        this.overMovie = overMovie
        hint = if (toAll) R.string.say_hint_all else R.string.say_hint
        field.setHint(hint)
        findViewById<View>(R.id.chatPin).visibility = if (overMovie && !toAll) VISIBLE else GONE
        pen?.visibility = if (overMovie && !toAll) VISIBLE else GONE
        secret?.visibility = if (overMovie && !toAll) VISIBLE else GONE
        dress()
        lines.removeAllViews()
        shown.clear()
        lastAt = 0
        before.forEach { add(it, arriving = false) }
        side = if (!overMovie) Gravity.CENTER_HORIZONTAL else Gravity.END
        setBackgroundResource(if (overMovie) R.drawable.chat_panel else R.drawable.chat_page)
        (layoutParams as FrameLayout.LayoutParams).gravity = side
        fit()
        stayAWhile()
        animate().cancel()
        visibility = VISIBLE
        alpha = 0f
        val from = 40 * dp * (if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1)
        translationX = if (overMovie) from else 0f
        translationY = if (overMovie) 0f else 60 * dp
        animate().alpha(1f).translationX(0f).translationY(0f).setDuration(380).setInterpolator(Motion.GLIDE).withEndAction(null)
        ViewCompat.requestApplyInsets(this)
        scrollDown()
    }

    /** Always dark over a movie. Elsewhere it's as light or dark as the phone. */
    private fun dress() {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        dark = overMovie || night
        val text = context.getColor(if (dark) R.color.white else R.color.on_pastel)
        val tint = ColorStateList.valueOf(text)
        val behind = ColorStateList.valueOf(if (dark) text else 0x80141414.toInt())
        findViewById<TextView>(R.id.chatTitle).setTextColor(text)
        findViewById<ImageView>(R.id.chatClose).imageTintList = tint
        field.setTextColor(text)
        field.setHintTextColor(quiet)
        field.backgroundTintList = behind
        chips.children.forEach {
            (it as TextView).setTextColor(text)
            it.backgroundTintList = behind
        }
        note.setTextColor(quiet)
        findViewById<TextView>(R.id.chatDelivered).setTextColor(quiet)
        findViewById<TypingDots>(R.id.chatTyping).dark = dark
    }

    private var dark = true
    private val quiet get() = if (dark) 0x99FFFFFF.toInt() else 0x99141414.toInt()

    /**
     * Beside the movie, or over all of it where there's little room. A keyboard on a phone held sideways leaves
     * only a strip: there the movie gets small on the left, and the words go beside it.
     */
    fun fit() {
        val all = parent as View
        val gap = (8 * dp).toInt()
        val room = all.height - keyboard
        val strip = overMovie && keyboard > 0 && room < 260 * dp && all.width > all.height
        for (id in intArrayOf(R.id.chatTop, R.id.chatChipsRow, R.id.chatQuickRow)) {
            findViewById<View>(id).visibility = if (strip) GONE else VISIBLE
        }
        val movie = if (strip) minOf((room * 16 / 9), (all.width * 0.42f).toInt()) + edges.left else 0
        val place = layoutParams as FrameLayout.LayoutParams
        place.setMargins(gap + edges.left, gap + edges.top, gap + edges.right, gap + maxOf(keyboard, edges.bottom))
        place.width = if (strip) {
            all.width - movie - edges.right - 2 * gap
        } else {
            minOf(((if (overMovie) 330 else 560) * dp).toInt(), all.width - 2 * gap - edges.left - edges.right)
        }
        if (strip) place.gravity = Gravity.END else if (keyboard == 0) place.gravity = side
        layoutParams = place
        onStrip(if (strip) Rect(0, 0, all.width - movie, keyboard) else Rect())
        scrollDown()
    }

    private var side = Gravity.END

    fun write() {
        field.requestFocus()
        window?.let { WindowCompat.getInsetsController(it, field).show(WindowInsetsCompat.Type.ime()) }
    }

    fun hideKeyboard() {
        windowInsetsController?.hide(WindowInsetsCompat.Type.ime())
        field.clearFocus()
    }

    private val window get() = (context as? Activity)?.window

    /** Closes by itself when nobody writes, reads or touches it for a while. */
    private fun stayAWhile() {
        removeCallbacks(leave)
        postDelayed(leave, STAYS_MS)
    }

    private val leave = Runnable {
        if (!overMovie) return@Runnable
        if (isOpen && keyboard == 0 && field.text.isEmpty()) onLeave() else stayAWhile()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        stayAWhile()
        return super.dispatchTouchEvent(event)
    }

    fun close() {
        if (!isOpen) return
        removeCallbacks(leave)
        hideKeyboard()
        visibility = GONE
        onStrip(Rect())
    }

    fun add(line: ChatLine) {
        showTyping(false)
        showDelivered(false)
        add(line, arriving = true)
        stayAWhile()
    }

    private val shown = HashMap<String, Pair<View, ChatLine>>()

    private var lastAt = 0L

    /** After a pause, when it was: in this phone's own way, with 12 or 24 hours. */
    private fun timeOf(at: Long) = TextView(context).apply {
        val today = DateUtils.isToday(at)
        val date = if (today) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL
        text = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME or date)
        textSize = 11f
        setTextColor(quiet)
        gravity = Gravity.CENTER
        setPadding(0, (14 * dp).toInt(), 0, 0)
    }

    /** From us or from the partner. */
    fun love(id: String, on: Boolean) {
        val (view, line) = shown[id] ?: return
        line.loved = on
        view.love(on)
    }

    private fun View.love(on: Boolean) {
        (background as Bubble).loved = on
        if (this is TextView) contentDescription = if (on) resources.getString(R.string.chat_loved, text) else text
    }

    @SuppressLint("ClickableViewAccessibility") // an extra
    private fun View.setOnDoubleTap(action: () -> Unit) {
        val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true
            override fun onSingleTapUp(event: MotionEvent) = performClick()

            override fun onDoubleTap(event: MotionEvent): Boolean {
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                action()
                return true
            }
        })
        setOnTouchListener { _, event -> taps.onTouchEvent(event) }
    }

    /** Under our last message, once the partner's phone has it. */
    fun showDelivered(on: Boolean) {
        val label = findViewById<TextView>(R.id.chatDelivered)
        Motion.show(label, on && lines.getChildAt(lines.childCount - 1)?.tag == true)
        scrollDown()
    }

    /** Dots while the partner writes. */
    fun showTyping(on: Boolean) {
        Motion.show(findViewById(R.id.chatTyping), on)
        if (on) scrollDown()
    }

    private fun add(line: ChatLine, arriving: Boolean) {
        // Only the last of several in a row has a tail, and they stay close together.
        if (line.at - lastAt > PAUSE_MS) lines.addView(timeOf(line.at))
        lastAt = line.at
        val last = lines.getChildAt(lines.childCount - 1)
        val sameWriter = last != null && last.tag == line.ours
        if (sameWriter) (last.background as Bubble).tail = false
        val view = if (line.voice == null) {
            Bubble.view(context, line.words, line.ours, dark)
        } else {
            VoiceView(context, voiceFile(line.id), line.voice, line.ours, dark)
        }
        view.tag = line.ours
        view.love(line.loved)
        if (line.id.isNotEmpty()) {
            shown[line.id] = view to line
            view.setOnDoubleTap {
                love(line.id, !line.loved)
                Motion.beat(view, 1.08f)
                onLove(line)
            }
        }
        val place = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = if (line.ours) Gravity.END else Gravity.START
            topMargin = ((if (sameWriter) 2 else 10) * dp).toInt()
            if (line.ours) marginStart = (40 * dp).toInt() else marginEnd = (40 * dp).toInt()
        }
        lines.addView(view, place)
        if (arriving) {
            view.scaleX = 0.8f
            view.scaleY = 0.8f
            view.post {
                view.pivotX = if (line.ours) view.width.toFloat() else 0f
                view.pivotY = view.height.toFloat()
                view.animate().scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(OvershootInterpolator(1.4f))
            }
        }
        scrollDown()
    }

    /** Whether something waits for the partner to be here. */
    fun showWaiting(waiting: Boolean) {
        val wanted = if (waiting) VISIBLE else GONE
        if (note.visibility != wanted) note.visibility = wanted
    }

    private fun take(give: (String) -> Unit) {
        val words = field.text.toString().trim()
        if (words.isEmpty()) return
        field.text.clear()
        give(words)
        if (overMovie) hideKeyboard() // to see the movie again
    }

    private fun scrollDown() {
        scroll.post { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    private companion object {
        const val STAYS_MS = 12_000L
        const val PAUSE_MS = 20 * 60_000L
    }
}
