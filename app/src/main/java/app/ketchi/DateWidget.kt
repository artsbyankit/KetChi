package app.ketchi

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews

/** On the home screen: how long until the next movie date. */
class DateWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, picture(context))
    }

    companion object {
        /** The date as last heard, or null when there is none. */
        fun keep(context: Context, date: Long?) {
            val prefs = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
            if (prefs.getLong("date", 0) == (date ?: 0)) return
            prefs.edit().putLong("date", date ?: 0).apply()
            val manager = AppWidgetManager.getInstance(context)
            manager.updateAppWidget(ComponentName(context, DateWidget::class.java), picture(context))
        }

        private fun picture(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.date_widget)
            val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            views.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))

            val date = context.getSharedPreferences("widget", Context.MODE_PRIVATE).getLong("date", 0)
            val left = date - System.currentTimeMillis()
            val days = daysUntil(date)
            val counts = date > 0 && left in 0..DateUtils.DAY_IN_MILLIS
            views.setViewVisibility(R.id.widgetClock, if (counts) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widgetBig, if (counts) View.GONE else View.VISIBLE)
            when {
                date == 0L || left < -3 * DateUtils.HOUR_IN_MILLIS -> {
                    views.setTextViewText(R.id.widgetBig, Hearts.plain("🩵"))
                    views.setTextViewText(R.id.widgetSmall, context.getString(R.string.widget_none))
                }
                left < 0 -> {
                    views.setTextViewText(R.id.widgetBig, context.getString(R.string.widget_now))
                    views.setTextViewText(R.id.widgetSmall, context.getString(R.string.row_date))
                }
                else -> {
                    if (counts) {
                        views.setChronometerCountDown(R.id.widgetClock, true)
                        views.setChronometer(R.id.widgetClock, SystemClock.elapsedRealtime() + left, null, true)
                    } else {
                        views.setTextViewText(R.id.widgetBig, context.resources.getQuantityString(R.plurals.widget_days, days, days))
                    }
                    // In this phone's own way, with 12 or 24 hours.
                    val at = DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL
                    views.setTextViewText(R.id.widgetSmall, DateUtils.formatDateTime(context, date, at))
                }
            }
            return views
        }

        private fun daysUntil(date: Long): Int {
            val zone = java.util.TimeZone.getDefault()
            val day = { at: Long -> (at + zone.getOffset(at)) / DateUtils.DAY_IN_MILLIS }
            return (day(date) - day(System.currentTimeMillis())).toInt()
        }
    }
}
