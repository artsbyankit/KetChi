package app.ketchi

import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.widget.Button

/** A row with a quieter second line. */
fun Button.showRow(title: String, detail: String?) {
    if (detail == null) {
        text = title
        return
    }
    text = SpannableString("$title\n$detail").apply {
        setSpan(RelativeSizeSpan(0.86f), title.length, length, 0)
        setSpan(ForegroundColorSpan(context.getColor(R.color.text_quiet)), title.length, length, 0)
    }
}
