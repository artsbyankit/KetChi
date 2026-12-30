package app.ketchi.tv

import android.content.ActivityNotFoundException
import android.view.Gravity
import app.ketchi.Updates
import kotlin.concurrent.thread

/** There is a newer KetChi. It is fetched here, and then Android asks whether to install it. */
class UpdateScreen(tv: MainActivity, newer: String) : Screen(tv) {
    @Volatile
    private var wanted = false
    private var asked = false

    private val words = tv.words(tv.getString(R.string.update_text), 22f, quiet = true).apply {
        gravity = Gravity.CENTER
        maxWidth = tv.dp(640)
    }
    override val first = tv.button(tv.getString(R.string.update_yes)) { if (!wanted) begin() }
    private val later = tv.button(tv.getString(R.string.update_later)) { tv.back() }

    override val view = tv.column(
        tv.words(tv.getString(R.string.update_ready, newer), 40f), words, tv.row(first, later), gap = 24,
    ).apply { gravity = Gravity.CENTER }

    private fun begin() {
        if (Updates.mayInstall(tv)) return fetch()
        words.text = tv.getString(R.string.update_allow)
        if (asked) try {
            tv.startActivity(Updates.allowPage(tv))
        } catch (_: ActivityNotFoundException) {
            words.text = tv.getString(R.string.update_allow_none)
        }
        asked = true
        first.text = tv.getString(R.string.update_allow_yes)
    }

    /** Back from Android's page. */
    override fun onLink() {
        if (asked && !wanted && Updates.mayInstall(tv)) fetch()
    }

    private fun fetch() {
        wanted = true
        first.text = tv.getString(R.string.update_yes)
        words.text = tv.getString(R.string.update_part, 0)
        thread {
            var shown = 0
            val problem = Updates.install(tv.applicationContext) { part ->
                val percent = (part * 100).toInt()
                if (percent != shown) tv.runOnUiThread { words.text = tv.getString(R.string.update_part, percent) }
                shown = percent
                wanted
            }
            tv.runOnUiThread {
                wanted = false
                words.text = tv.getString(
                    when (problem) {
                        Updates.Problem.NO_INTERNET -> R.string.online_offline
                        Updates.Problem.NO_ROOM -> R.string.update_no_room
                        Updates.Problem.NOT_OURS -> R.string.update_not_ours
                        null -> R.string.update_asks
                    },
                )
            }
        }
    }

    override fun onClosed() {
        wanted = false
    }
}
