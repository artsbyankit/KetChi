package app.ketchi.tv

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import app.ketchi.OUR_SUBTITLES
import java.util.Locale

/** The languages the viewer chose last. The next movie begins with them, if it has them. */
class LanguageChoice(context: Context) {
    private val kept = context.getSharedPreferences("languages", Context.MODE_PRIVATE)

    fun applyTo(player: Player) {
        val change = player.trackSelectionParameters.buildUpon()
        val words = kept.getString(WORDS, null)
        if (words == OFF) change.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true) else if (words != null) change.setPreferredTextLanguage(words)
        kept.getString(SOUND, null)?.let(change::setPreferredAudioLanguage)
        player.trackSelectionParameters = change.build()
    }

    /** [group] is null for no subtitles. */
    fun choose(player: Player, type: Int, group: Tracks.Group?) {
        val change = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, group == null)
        if (group != null) change.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        player.trackSelectionParameters = change.build()
        val language = if (group == null) OFF else group.getTrackFormat(0).language ?: return
        kept.edit().putString(if (type == C.TRACK_TYPE_TEXT) WORDS else SOUND, language).apply()
    }

    private companion object {
        const val WORDS = "words"
        const val SOUND = "sound"
        const val OFF = "off"
    }
}

/** Subtitles and sound, in a list at the side. The movie goes on beside it, so the choice can be seen and heard at once. */
class LanguageList(private val look: Context, private val choice: LanguageChoice, private val player: Player) : ScrollView(look) {
    private val list = LinearLayout(look).apply {
        orientation = LinearLayout.VERTICAL
        clipToPadding = false
        setPadding(look.dp(28), look.dp(27), look.dp(40), look.dp(27))
    }

    /** The first one for each kind that is in use, or the very first. */
    private var start: View? = null

    init {
        setBackgroundResource(R.drawable.side)
        isVerticalScrollBarEnabled = false
        isFocusable = false
        addView(list, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** Whether there is anything to choose. */
    fun hasChoice() = groups(C.TRACK_TYPE_TEXT).isNotEmpty() || groups(C.TRACK_TYPE_AUDIO).size > 1

    private fun groups(type: Int) = player.currentTracks.groups.filter { it.type == type && it.isTrackSupported(0, true) }

    /** Built each time it opens, as each movie has its own. */
    fun open() {
        list.removeAllViews()
        start = null
        val words = groups(C.TRACK_TYPE_TEXT)
        if (words.isNotEmpty()) section(R.string.languages_words, C.TRACK_TYPE_TEXT, words, canBeOff = true)
        val sound = groups(C.TRACK_TYPE_AUDIO)
        if (sound.size > 1) section(R.string.languages_sound, C.TRACK_TYPE_AUDIO, sound, canBeOff = false)
        val rows = (0 until list.childCount).map(list::getChildAt).filter(View::isFocusable)
        for (row in rows) {
            row.nextFocusLeftId = row.id
            row.nextFocusRightId = row.id
        }
        rows.firstOrNull()?.let { it.nextFocusUpId = it.id }
        rows.lastOrNull()?.let { it.nextFocusDownId = it.id }
        val first = start ?: rows.firstOrNull()
        first?.requestFocus()
        // It can only scroll there after it has been laid out.
        post { first?.let { scrollTo(0, maxOf(0, it.top - height / 2)) } }
    }

    private fun section(title: Int, type: Int, groups: List<Tracks.Group>, canBeOff: Boolean) {
        list.addView(look.words(look.getString(title), 20f, quiet = true), place(if (list.childCount == 0) 0 else 24))
        val rows = mutableListOf<View>()
        fun row(name: String, group: Tracks.Group?, on: Boolean) {
            val row = look.button(name) {}
            row.setOnClickListener {
                choice.choose(player, type, group)
                rows.forEach { other -> other.isSelected = other === row }
            }
            row.id = View.generateViewId()
            row.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            row.setBackgroundResource(R.drawable.bare)
            row.isSelected = on
            row.maxLines = 1
            row.ellipsize = TextUtils.TruncateAt.END
            if (on && start == null) start = row
            rows += row
            list.addView(row, place(6))
        }
        val named = groups.map { it to nameOf(it.getTrackFormat(0)) }
        if (canBeOff) row(look.getString(R.string.languages_off), null, groups.none { it.isSelected })
        for ((group, name) in named.sortedWith(compareBy({ (group, _) -> rank(group.getTrackFormat(0)) }, { it.second }))) row(name, group, group.isSelected)
    }

    private fun place(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = look.dp(top) }

    /** The language of the TV first, then English, then the rest by name. */
    private fun rank(format: Format) = when (format.language?.let { Locale.forLanguageTag(it).language }) {
        Locale.getDefault().language -> 0
        "en" -> 1
        else -> 2
    }

    /** "English", or "English · SDH" when the file says more about it. */
    private fun nameOf(format: Format): String {
        if (format.id.orEmpty().endsWith(OUR_SUBTITLES)) return look.getString(R.string.languages_file)
        val language = format.language?.takeIf { it != C.LANGUAGE_UNDETERMINED }?.let { Locale.forLanguageTag(it).displayName }
            ?.replaceFirstChar(Char::uppercase)
        val label = format.label?.trim()?.takeIf { it.isNotEmpty() && !it.equals(language, ignoreCase = true) }
        return listOfNotNull(language, label).joinToString(" · ").ifEmpty { look.getString(R.string.languages_unknown) }
    }
}
