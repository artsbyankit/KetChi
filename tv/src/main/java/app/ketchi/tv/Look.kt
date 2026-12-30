package app.ketchi.tv

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** What all screens are made of. Sizes are for a sofa's distance: nothing to read is smaller than 18sp. */

private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

fun Context.dp(size: Int) = (size * resources.displayMetrics.density).toInt()

fun Context.words(text: CharSequence, size: Float, quiet: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(getColor(if (quiet) R.color.quiet else R.color.text))
    if (!quiet) {
        typeface = medium
        letterSpacing = -0.01f
    }
    setLineSpacing(0f, 1.1f)
}

fun Context.button(text: CharSequence, icon: Int? = null, action: () -> Unit) = Button(this).apply {
    this.text = text
    textSize = 20f
    isAllCaps = false
    typeface = medium
    letterSpacing = 0f
    setTextColor(getColorStateList(R.color.on_button))
    setBackgroundResource(R.drawable.button)
    minHeight = dp(56)
    minimumHeight = dp(56)
    setPadding(dp(if (icon == null) 28 else 22), 0, dp(28), 0)
    if (icon != null) {
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        compoundDrawablePadding = dp(12)
        compoundDrawableTintList = getColorStateList(R.color.on_button)
    }
    setOnClickListener { action() }
    Motion.giveLife(this, 1.06f)
}

/** A round one, [size] across. */
fun Context.iconButton(icon: Int, says: Int, size: Int = 60, action: () -> Unit) = ImageButton(this).apply {
    setImageResource(icon)
    imageTintList = getColorStateList(R.color.on_button)
    contentDescription = getString(says)
    setBackgroundResource(R.drawable.button)
    setPadding(0, 0, 0, 0)
    layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    setOnClickListener { action() }
    Motion.giveLife(this, 1.12f)
}

fun Context.column(vararg views: View, gap: Int = 20) = line(LinearLayout.VERTICAL, gap, views)

fun Context.row(vararg views: View, gap: Int = 16) = line(LinearLayout.HORIZONTAL, gap, views).also {
    val buttons = views.filter(View::isFocusable)
    if (buttons.isNotEmpty()) keepInside(buttons.first(), buttons.last())
}

/** At either end the remote stays where it is, instead of jumping to another row. */
fun keepInside(first: View, last: View) {
    for (end in listOf(first, last)) if (end.id == View.NO_ID) end.id = View.generateViewId()
    if (first.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
        last.nextFocusLeftId = last.id
        first.nextFocusRightId = first.id
    } else {
        first.nextFocusLeftId = first.id
        last.nextFocusRightId = last.id
    }
}

private fun Context.line(direction: Int, gap: Int, views: Array<out View>) = LinearLayout(this).apply {
    orientation = direction
    clipChildren = false
    clipToPadding = false
    if (direction == LinearLayout.HORIZONTAL) gravity = Gravity.CENTER_VERTICAL
    views.forEachIndexed { index, view ->
        val place = view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        if (index > 0) if (direction == LinearLayout.VERTICAL) place.topMargin = dp(gap) else place.marginStart = dp(gap)
        addView(view, place)
    }
}

/** Reactions, and the three most used messages, which get pinned. All in one row that holds still. Nobody has to type with a remote. */
class Sayings(context: Context, react: (Reaction) -> Unit, send: (String) -> Unit, speak: () -> Unit) : LinearLayout(context) {
    /** Typing with a remote is no fun, but it has a microphone. */
    private val speaking = context.iconButton(R.drawable.microphone, R.string.speak, size = 50) { speak() }
    private val reactions = Reaction.entries.map { reaction ->
        val button = if (reaction.picture != null) {
            context.iconButton(reaction.picture, reaction.title, size = 50) { react(reaction) }.apply {
                imageTintList = null
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            }
        } else {
            context.button(reaction.sign.orEmpty()) { react(reaction) }.apply {
                contentDescription = context.getString(reaction.title)
                textSize = 23f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                includeFontPadding = false
                layoutParams = LayoutParams(context.dp(50), context.dp(50))
                Motion.giveLife(this, 1.16f)
            }
        }
        button.setOnFocusChangeListener { view, focused -> if (focused) Motion.swing(view, -16f) }
        button
    }
    private val messages = resources.getStringArray(R.array.messages).map { message ->
        context.button(message) { send(message) }.apply {
            textSize = 17f
            minHeight = 0
            minimumHeight = 0
            maxLines = 1
            setPadding(context.dp(11), 0, context.dp(11), 0)
            layoutParams = LayoutParams(WRAP_CONTENT, context.dp(50))
        }
    }

    init {
        gravity = Gravity.CENTER
        clipChildren = false
        addView(context.row(*(listOf(speaking) + reactions + messages).toTypedArray(), gap = 4))
    }

    /** Where the remote starts. */
    fun choose() = speaking.requestFocus()

    /** For when they appear. */
    fun pop() = Motion.pop(listOf(speaking) + reactions + messages)
}
