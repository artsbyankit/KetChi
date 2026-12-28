package app.ketchi.tv

import android.content.Context
import android.net.Uri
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
import app.ketchi.OnlineAnswer
import app.ketchi.OnlineSubtitles
import app.ketchi.OnlineSubtitlesSearch
import app.ketchi.titleOf
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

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
class LanguageList(
    private val look: Context, private val choice: LanguageChoice, private val player: Player, private val online: Online,
) : ScrollView(look) {
    /** What the list needs to know to find subtitles online. */
    interface Online {
        /** The file, if it is on this TV, and its name. */
        val movie: Pair<Uri?, String>
        fun use(file: File, name: String)
        var lightsUp: Boolean
    }

    private val kept = look.getSharedPreferences("languages", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor()

    /** What the list waits for. Whoever goes away or asks for something else doesn't want the old answer. */
    private var asked = 0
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
    fun hasChoice() = OnlineSubtitlesSearch.isPossible || groups(C.TRACK_TYPE_TEXT).isNotEmpty() || groups(C.TRACK_TYPE_AUDIO).size > 1

    private fun groups(type: Int) = player.currentTracks.groups.filter { it.type == type && it.isTrackSupported(0, true) }

    /** Built each time it opens, as each movie has its own. */
    fun open() {
        begin()
        val words = groups(C.TRACK_TYPE_TEXT)
        if (words.isNotEmpty()) section(R.string.languages_words, C.TRACK_TYPE_TEXT, words, canBeOff = true)
        if (words.isEmpty()) heading(look.getString(R.string.languages_words))
        if (OnlineSubtitlesSearch.isPossible) line(look.getString(R.string.online_title)) { search() }
        if (words.isNotEmpty()) {
            line(look.getString(if (online.lightsUp) R.string.words_light_on else R.string.words_light_off)) {
                online.lightsUp = !online.lightsUp
                open()
            }
        }
        val sound = groups(C.TRACK_TYPE_AUDIO)
        if (sound.size > 1) section(R.string.languages_sound, C.TRACK_TYPE_AUDIO, sound, canBeOff = false)
        finish()
    }

    // ---- Subtitles from OpenSubtitles.com ----

    /** Only when asked, as they then see which movie it is. */
    private fun search(language: String = kept.getString("online", null) ?: OnlineSubtitlesSearch.languages().first()) {
        val (uri, name) = online.movie
        val spoken = OnlineSubtitlesSearch.nameOf(language)
        begin()
        heading(look.getString(R.string.online_looking, titleOf(name), spoken))
        line(look.getString(R.string.online_back)) { open() }
        finish()
        ask({ OnlineSubtitlesSearch.search(look, uri, name, language) }) { answer ->
            val found = (answer as? OnlineAnswer.Found)?.it
            begin()
            heading(
                when {
                    found == null -> look.getString(if (answer is OnlineAnswer.NoInternet) R.string.online_offline else R.string.online_trouble)
                    found.isEmpty() -> look.getString(R.string.online_none, titleOf(name), spoken)
                    found.any { it.fits } -> look.getString(R.string.online_star, spoken)
                    else -> spoken
                },
            )
            if (found == null) line(look.getString(R.string.online_again)) { search(language) }
            else kept.edit().putString("online", language).apply()
            for (one in found.orEmpty().take(MOST)) {
                line(if (one.fits) look.getString(R.string.online_fits, one.name) else one.name) { fetch(one, name) }
            }
            line(look.getString(R.string.online_language)) { chooseLanguage() }
            line(look.getString(R.string.online_back)) { open() }
            heading(look.getString(R.string.online_text)) // they ask for these words wherever people search
            finish()
        }
    }

    private fun fetch(which: OnlineSubtitles, movie: String) {
        begin()
        heading(look.getString(R.string.online_coming))
        line(look.getString(R.string.online_back)) { open() }
        finish()
        ask({ OnlineSubtitlesSearch.fetch(look, which) }) { answer ->
            if (answer is OnlineAnswer.Found) {
                online.use(answer.it, "${titleOf(movie)}.${which.language}.srt")
                return@ask open()
            }
            begin()
            heading(
                when (answer) {
                    is OnlineAnswer.Enough -> if (answer.again.isEmpty()) look.getString(R.string.online_enough) else look.getString(R.string.online_enough_until, answer.again)
                    is OnlineAnswer.NoInternet -> look.getString(R.string.online_offline)
                    else -> look.getString(R.string.online_trouble)
                },
            )
            line(look.getString(R.string.online_back)) { open() }
            finish()
        }
    }

    private fun chooseLanguage() {
        begin()
        heading(look.getString(R.string.online_language))
        val ours = OnlineSubtitlesSearch.languages()
        for (code in ours + (OnlineSubtitlesSearch.allLanguages() - ours.toSet())) line(OnlineSubtitlesSearch.nameOf(code)) { search(code) }
        finish()
    }

    private fun <T> ask(work: () -> T, then: (T) -> Unit) {
        val mine = ++asked
        worker.execute {
            val answer = work()
            post { if (mine == asked && visibility == VISIBLE) then(answer) }
        }
    }

    // ---- Building the list ----

    private fun begin() {
        asked++
        list.removeAllViews()
        start = null
    }

    private fun heading(words: String) {
        list.addView(look.words(words, 20f, quiet = true), place(if (list.childCount == 0) 0 else 24))
    }

    private fun line(name: String, chosen: () -> Unit) {
        val row = look.button(name) { chosen() }
        row.id = View.generateViewId()
        row.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        row.setBackgroundResource(R.drawable.bare)
        row.maxLines = 1
        row.ellipsize = TextUtils.TruncateAt.END
        list.addView(row, place(6))
    }

    private fun finish() {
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
        heading(look.getString(title))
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

    private companion object {
        const val MOST = 15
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
