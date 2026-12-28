package app.ketchi

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** A title, a few words, a list and one or two buttons: what every sheet and page is made of. */
@Suppress("UNCHECKED_CAST") // T is always the class itself, so calls can follow each other
abstract class Contents<T : Contents<T>>(
    protected val activity: Activity,
    layout: Int,
    title: String,
    text: String?,
) {
    protected val root: View = activity.layoutInflater.inflate(layout, null)
    private val items: ViewGroup = root.findViewById(R.id.items)
    private val primary: Button = root.findViewById(R.id.primary)
    private val secondary: Button = root.findViewById(R.id.secondary)
    protected var field: EditText? = null
        private set

    init {
        root.findViewById<TextView>(R.id.title).text = title
        (items.parent.parent as View).clipToOutline = true // keeps a long list inside the round corners
        root.findViewById<TextView>(R.id.text).show(text)
    }

    protected abstract fun close()

    private fun TextView.show(words: String?) {
        text = words
        visibility = if (words == null) View.GONE else View.VISIBLE
    }

    private fun <V : View> add(layout: Int): V {
        val view = activity.layoutInflater.inflate(layout, items, false) as V
        items.addView(view)
        return view
    }

    /** A small heading above the next few items. */
    fun section(title: Int): T {
        add<TextView>(R.layout.section).setText(title)
        return this as T
    }

    /** One choice from a list. With [stay], choosing it doesn't close the list. */
    fun item(title: String, detail: String? = null, stay: Boolean = false, icon: Int = 0, chosen: () -> Unit): T {
        val button = add<Button>(R.layout.sheet_item)
        if (icon != 0) {
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            button.compoundDrawablePadding = (18 * activity.resources.displayMetrics.density).toInt()
        }
        button.showRow(title, detail)
        button.setOnClickListener {
            if (!stay) close()
            chosen()
        }
        return this as T
    }

    fun item(title: Int, stay: Boolean = false, chosen: () -> Unit) =
        item(activity.getString(title), null, stay, chosen = chosen)

    /** A choice with a picture, which may arrive later through the returned function. */
    fun pictureItem(
        title: String,
        detail: String,
        stay: Boolean = false,
        chosen: () -> Unit,
    ): (Bitmap?) -> Unit {
        val row = add<View>(R.layout.movie_item)
        row.findViewById<TextView>(R.id.name).text = title
        row.findViewById<TextView>(R.id.detail).text = detail
        val picture = row.findViewById<ImageView>(R.id.picture)
        picture.clipToOutline = true
        row.setOnClickListener {
            if (!stay) close()
            chosen()
        }
        return {
            if (it != null) {
                picture.setImageBitmap(it)
                picture.imageAlpha = 0
                ValueAnimator.ofInt(0, 255).setDuration(350).apply { addUpdateListener { now -> picture.imageAlpha = now.animatedValue as Int } }.start()
            }
        }
    }

    /** The small feelings to send, side by side. */
    fun reactions(chosen: (Reaction) -> Unit): T {
        val row = add<LinearLayout>(R.layout.reaction_row)
        for (reaction in Reaction.entries) {
            val view = sign(activity, reaction)
            view.setOnClickListener {
                close()
                chosen(reaction)
            }
            row.addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        return this as T
    }

    /** A line in large letters, such as the party code. */
    fun large(words: String): T {
        val view = add<TextView>(R.layout.large_text)
        view.text = words
        view.post { Motion.pop(view, delay = 160, from = 0.5f) }
        return this as T
    }

    /** Something that isn't in any other list. */
    fun custom(view: View): T {
        items.addView(view)
        return this as T
    }

    /** For the other phone's camera. */
    fun qrCode(words: String): T {
        val view = add<ImageView>(R.layout.qr_code)
        view.setImageDrawable(BitmapDrawable(activity.resources, QrCode.picture(words)).apply { isFilterBitmap = false })
        view.clipToOutline = true
        return this as T
    }

    /** Something to type. The answer goes to [done], which returns whether it's any good. */
    fun field(value: String, hint: Int, type: Int, button: Int, stay: Boolean = false, code: Boolean = false, done: (String) -> Boolean): T {
        val field = add<EditText>(if (code) R.layout.sheet_code else R.layout.sheet_field)
        this.field = field
        field.inputType = InputType.TYPE_CLASS_TEXT or type
        field.setHint(hint)
        field.setText(value)
        field.setSelection(field.length())
        var taken = false // the keyboard's key can arrive twice
        val finish = {
            if (!taken && done(field.text.toString().trim())) {
                taken = true
                if (stay) field.windowInsetsController?.hide(WindowInsets.Type.ime()) else close()
            }
        }
        field.setOnEditorActionListener { _, action, key ->
            val enter = key?.keyCode == KeyEvent.KEYCODE_ENTER && key.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_DONE || enter) finish()
            true
        }
        // Below a list it would slide out of reach, so there it stays with the field.
        val confirm = if (stay) add<Button>(R.layout.field_button) else primary
        confirm.show(activity.getString(button))
        confirm.setOnClickListener { finish() }
        return this as T
    }

    /** The main button answers in its own place for a moment. */
    fun answer(words: Int) {
        val before = primary.text
        Motion.say(primary, activity.getString(words))
        primary.postDelayed({ Motion.say(primary, before) }, 1_800)
    }

    fun primary(words: Int, stay: Boolean = false, chosen: () -> Unit) = button(primary, words, stay, chosen)

    fun secondary(words: Int, stay: Boolean = false, chosen: () -> Unit = {}) =
        button(secondary, words, stay, chosen)

    /** For what can't be undone: hold the button until it has filled up. Letting go stops it. */
    fun holdPrimary(words: Int, time: Long = HOLD_MS, chosen: () -> Unit): T {
        primary(words, chosen = chosen)
        hold(primary, time, let = {}) {
            close()
            chosen()
        }
        return this as T
    }

    /** At the top left, away from everything that is tapped often. A short tap only says what to do. */
    fun holdCorner(words: Int, time: Long, tapped: () -> Unit, chosen: () -> Unit): T {
        val corner = root.findViewById<Button>(R.id.corner)
        corner.show(activity.getString(words))
        corner.setOnClickListener { chosen() } // only a screen reader gets here
        hold(corner, time, tapped, chosen)
        return this as T
    }

    @SuppressLint("ClickableViewAccessibility") // a screen reader's double tap still works, through the click listener
    private fun hold(button: Button, time: Long, let: () -> Unit, chosen: () -> Unit) {
        val pill = GradientDrawable().apply {
            cornerRadius = 100 * activity.resources.displayMetrics.density
            setColor(activity.getColor(R.color.hold))
        }
        val fill = ClipDrawable(pill, Gravity.START, ClipDrawable.HORIZONTAL)
        button.background = LayerDrawable(listOfNotNull(button.background, fill).toTypedArray())
        val filling = ValueAnimator.ofInt(0, FULL)
        filling.interpolator = LinearInterpolator()
        filling.addUpdateListener { fill.level = it.animatedValue as Int }
        var done = false
        // Not the animation's end: phones can have animations turned off, which end at once.
        val held = Runnable {
            done = true
            button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            chosen()
        }
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    done = false
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    filling.duration = time
                    filling.start()
                    view.postDelayed(held, time)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(held)
                    filling.cancel()
                    fill.level = 0
                    if (!done && event.actionMasked == MotionEvent.ACTION_UP) let()
                }
            }
            true
        }
    }

    private fun button(button: Button, words: Int, stay: Boolean, chosen: () -> Unit): T {
        button.show(activity.getString(words))
        button.setOnClickListener {
            if (!stay) close()
            chosen()
        }
        return this as T
    }

    companion object {
        private const val FULL = 10_000 // where a ClipDrawable shows everything
        private const val HOLD_MS = 2_500L

        /** For a connection, which nobody should lose by accident. */
        const val HOLD_TO_FORGET_MS = 5_000L

        /** A button that shows a small feeling. */
        fun sign(context: Context, reaction: Reaction): View {
            val view = if (reaction.sign == null) {
                ImageView(context).apply {
                    setImageResource(reaction.picture ?: R.drawable.bubbles)
                    scaleType = ImageView.ScaleType.CENTER
                }
            } else {
                TextView(context).apply {
                    text = reaction.sign
                    setTextColor(context.getColor(R.color.text)) // a see-through colour would fade the pictures too
                    textSize = 26f
                    gravity = Gravity.CENTER
                }
            }
            view.contentDescription = context.getString(reaction.title)
            view.setBackgroundResource(R.drawable.round_ripple)
            return view
        }
    }
}
