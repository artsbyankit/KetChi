package app.ketchi

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.content.res.ColorStateList
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import app.ketchi.databinding.ActivityMainBinding
import java.util.Calendar
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Together { OFFLINE, FULL, ALONE, WITHOUT_MOVIE, DIFFERENT, READY }

/** The part of the first screen about the next movie date: when it is and who is ready. */
class PlanCard(
    private val activity: ComponentActivity,
    private val ui: ActivityMainBinding,
    private val pages: Pages,
) {
    private var plan: Plan? = null
    private var newDate: Long? = null

    /** We are at this friend's instead of the partner's. */
    var friend: String? = null
    val partnerMovie get() = plan?.partnerMovie

    /** They use a browser, so a movie can't go from one to the other. */
    val partnerIsWeb get() = plan?.partnerIsWeb == true

    /** They have KetChi open. */
    var partnerOnline = false
        private set

    /** They are in the movie already. */
    var partnerWaits = false
        private set

    /** The next movie date. One from this morning or before is over. */
    private val date get() = plan?.date?.takeIf { it > System.currentTimeMillis() - OVER_AFTER_MS }

    /** "In 25 minutes", when the date is that close. */
    fun startsSoon(): String? =
        date?.takeIf { it - System.currentTimeMillis() in DateUtils.MINUTE_IN_MILLIS..DateUtils.HOUR_IN_MILLIS }?.let(::countdown)

    /** "In 3 days", or "Now" from the minute it starts. */
    private fun countdown(date: Long): String {
        val now = System.currentTimeMillis()
        if (date - now < DateUtils.MINUTE_IN_MILLIS) return activity.getString(R.string.date_now)
        val step = if (date - now < DateUtils.HOUR_IN_MILLIS) DateUtils.MINUTE_IN_MILLIS else DateUtils.HOUR_IN_MILLIS
        return DateUtils.getRelativeTimeSpanString(date, now, step, 0).toString()
    }

    /** Where the two of them are with getting ready. Null while that isn't known. */
    var together: Together? = null
        private set

    /** What the last update was about, and when it went out. */
    private var sent: List<Any?>? = null
    private var sentAt = 0L

    init {
        ui.date.setOnClickListener { showDatePage() }
        show(null)
    }

    /** Call this about once a second while the first screen is showing. */
    suspend fun refresh(relay: String?, code: String, clientId: String, movie: MovieInfo?, watching: Boolean, isTv: Boolean = false) {
        this.isTv = isTv
        val about = listOf(relay, code, movie, newDate, watching)
        val now = System.currentTimeMillis()
        if (about == sent && now - sentAt < CHECK_EVERY_MS) return
        if (sent != null && (sent?.get(0) != relay || sent?.get(1) != code)) show(null) // someone else's plan
        sent = about
        sentAt = now
        if (relay == null) return show(null)

        val date = newDate
        val result = withContext(Dispatchers.IO) { updatePlan(relay, code, clientId, movie, date, watching) }
        if (sent != about) return
        if (result !is PlanResult.Offline && newDate == date) {
            newDate = null
            sent = listOf(relay, code, movie, null, watching)
        }
        show(result)
    }

    /** The partner waits on their own TV. It knows no movie dates; those are kept with their phone. */
    private var isTv = false

    private fun show(result: PlanResult?) {
        plan = (result as? PlanResult.Known)?.plan ?: plan.takeIf { result is PlanResult.Offline }
        val plan = plan
        if (result is PlanResult.Known && !isTv) DateWidget.keep(activity, date)
        val date = date?.let { describe(it, plan?.partnerZone) + "\n" + countdown(it) }
        ui.date.visibility = if (plan == null || isTv) View.GONE else View.VISIBLE
        ui.date.showRow(activity.getString(R.string.row_date), date ?: activity.getString(R.string.row_date_none))
        showPartner(plan.takeIf { result is PlanResult.Known })
        together = when {
            result == null -> null
            result is PlanResult.Offline -> Together.OFFLINE
            result is PlanResult.Full -> Together.FULL
            plan?.partnerZone == null -> Together.ALONE
            plan.partnerMovie == null -> Together.WITHOUT_MOVIE
            plan.match == Match.DIFFERENT -> Together.DIFFERENT
            else -> Together.READY
        }
    }

    /** Both phones show this, so each knows when the other one is there. */
    private fun showPartner(plan: Plan?) {
        Motion.show(ui.partner, plan?.partnerZone != null)
        partnerOnline = plan?.online == true
        dressPartner(plan?.watching == true)
        if (plan == null) return
        val friend = friend
        if (friend != null) {
            ui.partner.text = activity.getString(if (plan.watching) R.string.friend_watching else if (plan.online) R.string.friend_online else R.string.friend_offline, friend)
        } else ui.partner.setText(
            when {
                plan.watching -> R.string.partner_watching
                plan.online -> R.string.partner_online
                else -> R.string.partner_offline
            },
        )
        if (partnerWaits) {
            // A soft heartbeat.
            ui.partner.animate().scaleX(1.05f).scaleY(1.05f).setDuration(260)
                .withEndAction { ui.partner.animate().scaleX(1f).scaleY(1f).setDuration(420) }
        }
        ui.partner.alpha = if (plan.online) 1f else 0.7f
        ui.partner.setCompoundDrawablesRelativeWithIntrinsicBounds(if (plan.online) R.drawable.heart_small else 0, 0, 0, 0)
    }

    /** Large and blue while they wait for us. */
    private fun dressPartner(waits: Boolean) {
        if (waits == partnerWaits) return
        partnerWaits = waits
        ui.partner.setBackgroundResource(if (waits) R.drawable.partner_waiting else R.drawable.partner_pill)
        ui.partner.setTextColor(activity.getColor(if (waits) R.color.on_pastel else R.color.text))
        ui.partner.textSize = if (waits) 17f else 14f
        ui.partner.compoundDrawableTintList = if (waits) ColorStateList.valueOf(activity.getColor(R.color.on_pastel)) else null
        if (waits) ui.partner.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** "Up.mkv, 1:36:12", as the partner has it. */
    fun describePartnerMovie(): String {
        val movie = plan?.partnerMovie ?: return ""
        val length = movie.duration?.let { DateUtils.formatElapsedTime(it / 1000) }
        return listOfNotNull(titleOf(movie.name), length).joinToString(", ")
    }

    /** "Sat 2 Jan, 9:00 pm", and what the clock will say for the partner if that's different. */
    private fun describe(date: Long, partnerZone: TimeZone?): String {
        val here = format(date, "EEE d MMM", TimeZone.getDefault()) + ", " + time(date, TimeZone.getDefault())
        if (partnerZone == null || partnerZone.getOffset(date) == TimeZone.getDefault().getOffset(date)) return here
        val day = format(date, "EEE", partnerZone)
        val sameDay = day == format(date, "EEE", TimeZone.getDefault())
        val there = (if (sameDay) "" else "$day ") + time(date, partnerZone)
        return here + "\n" + activity.getString(R.string.partner_time, there)
    }

    private fun time(date: Long, zone: TimeZone) =
        format(date, if (DateFormat.is24HourFormat(activity)) "Hm" else "hm", zone)

    private fun format(date: Long, parts: String, zone: TimeZone): String {
        val pattern = DateFormat.getBestDateTimePattern(activity.resources.configuration.locales[0], parts)
        return java.text.SimpleDateFormat(pattern, activity.resources.configuration.locales[0])
            .apply { timeZone = zone }.format(Date(date))
    }

    private fun showDatePage() {
        val title = activity.getString(R.string.row_date)
        val date = date
        if (date == null) {
            val page = Page(pages, title, activity.getString(R.string.date_page_text))
            suggestions().forEach { (name, at) -> page.item(name, describe(at, plan?.partnerZone)) { newDate = at } }
            page.item(R.string.date_other, stay = true) { pickDate() }.show()
            return
        }
        Page(pages, title, describe(date, plan?.partnerZone))
            .item(R.string.date_calendar, stay = true) { addToCalendar(date) }
            .item(R.string.date_change, stay = true) { pickDate() }
            .item(R.string.date_remove) { newDate = 0 }
            .show()
    }

    /** Nine in the evening, on the days people usually pick. */
    private fun suggestions(): List<Pair<String, Long>> {
        val evening = Calendar.getInstance()
        evening.set(Calendar.HOUR_OF_DAY, 21)
        listOf(Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND).forEach { evening.set(it, 0) }
        val days = mutableListOf<Pair<String, Long>>()
        if (evening.timeInMillis > System.currentTimeMillis()) {
            days += activity.getString(R.string.date_tonight) to evening.timeInMillis
        }
        evening.add(Calendar.DAY_OF_MONTH, 1)
        days += activity.getString(R.string.date_tomorrow) to evening.timeInMillis
        do evening.add(Calendar.DAY_OF_MONTH, 1) while (evening.get(Calendar.DAY_OF_WEEK) != Calendar.SATURDAY)
        days += format(evening.timeInMillis, "EEEE", TimeZone.getDefault()) to evening.timeInMillis
        return days
    }

    private fun pickDate() {
        val at = Calendar.getInstance()
        at.timeInMillis = date ?: (System.currentTimeMillis() + DateUtils.DAY_IN_MILLIS)
        val dates = DatePickerDialog(activity, { _, year, month, day ->
            TimePickerDialog(activity, { _, hour, minute ->
                at.set(year, month, day, hour, minute, 0)
                at.set(Calendar.MILLISECOND, 0)
                if (at.timeInMillis < System.currentTimeMillis()) {
                    Toast.makeText(activity, R.string.date_passed, Toast.LENGTH_LONG).show()
                } else {
                    newDate = at.timeInMillis
                    pages.back()
                }
            }, at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE), DateFormat.is24HourFormat(activity)).show()
        }, at.get(Calendar.YEAR), at.get(Calendar.MONTH), at.get(Calendar.DAY_OF_MONTH))
        dates.datePicker.minDate = System.currentTimeMillis()
        dates.show()
    }

    /** The calendar app does the reminding, so KetChi doesn't need to run in the background. */
    private fun addToCalendar(date: Long) {
        val event = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, Hearts.plain(activity.getString(R.string.date_title)))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, date)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, date + 2 * DateUtils.HOUR_IN_MILLIS)
        try {
            activity.startActivity(event)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.no_calendar, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val CHECK_EVERY_MS = 10_000
        const val OVER_AFTER_MS = 5 * DateUtils.HOUR_IN_MILLIS
    }
}
