package app.ketchi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.widget.EditText

/** A small box for each letter of a code, as on the TV. A whole message with a code in it can be pasted, too. */
@SuppressLint("AppCompatCustomView")
class CodeField(context: Context, attrs: AttributeSet) : EditText(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.line) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * dp
        color = context.getColor(R.color.blue)
    }
    private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.text)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        background = null
        isCursorVisible = false
        setTextColor(Color.TRANSPARENT)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(text: Editable) {
                val clean = codeFrom(text.toString())
                if (clean != text.toString()) text.replace(0, text.length, clean)
                invalidate()
            }
        })
    }

    private fun codeFrom(typed: String): String {
        val letters = typed.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        if (letters.length <= LETTERS) return letters
        val inMessage = Regex("KetChi code: *([A-Z0-9]{4}) ?([A-Z0-9]{4})").findAll(typed).lastOrNull()
            ?: Regex("\\b([A-Z0-9]{4}) ?([A-Z0-9]{4})\\b").findAll(typed).lastOrNull()
        return inMessage?.let { it.groupValues[1] + it.groupValues[2] } ?: letters.take(LETTERS)
    }

    /** Letters always go to the end, wherever the finger was. */
    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        val length = text?.length ?: return
        if (start == end && end != length) setSelection(length)
    }

    override fun onDraw(canvas: Canvas) {
        val gap = 6 * dp
        val middle = 8 * dp // so eight letters are easier to read
        val wide = minOf((width - gap * (LETTERS - 1) - middle) / LETTERS, 44 * dp)
        val tall = minOf(wide * 1.3f, height.toFloat() - 4 * dp)
        val all = wide * LETTERS + gap * (LETTERS - 1) + middle
        val typed = text?.toString().orEmpty()
        letter.textSize = tall * 0.5f
        var left = scrollX + (width - all) / 2
        val top = (height - tall) / 2
        for (index in 0 until LETTERS) {
            canvas.drawRoundRect(left, top, left + wide, top + tall, 9 * dp, 9 * dp, box)
            if (isFocused && index == minOf(typed.length, LETTERS - 1)) canvas.drawRoundRect(left, top, left + wide, top + tall, 9 * dp, 9 * dp, edge)
            typed.getOrNull(index)?.let {
                canvas.drawText(it.toString(), left + wide / 2, top + tall / 2 - (letter.ascent() + letter.descent()) / 2, letter)
            }
            left += wide + gap + if (index == LETTERS / 2 - 1) middle else 0f
        }
    }

    private companion object {
        const val LETTERS = 8
    }
}
