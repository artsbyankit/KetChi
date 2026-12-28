package app.ketchi

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import kotlin.concurrent.thread

/**
 * Looks now and then whether the partner is waiting in a movie, while KetChi is closed. There's no server that
 * could tell this phone, so it asks the partner's phone itself. Android allows that every 15 minutes at most.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WaitingCheck : JobService() {
    @Volatile
    private var stopped = false

    override fun onStartJob(job: JobParameters): Boolean {
        stopped = false
        thread {
            val post = Post.of(this)
            if (!onScreen) {
                post.onUnread = ::tellMessage
                post.start()
                if (partnerWaits()) tell()
                if (!onScreen) post.stop()
                // The service may have had to end, after hours or a restart. This goes on with it for a while.
                if (!stopped && !onScreen) AheadWork.run(this, AHEAD_MS) {}
            }
            jobFinished(job, false)
        }
        return true
    }

    override fun onStopJob(job: JobParameters): Boolean {
        stopped = true
        if (!onScreen) AheadWork.stop()
        return false
    }

    /** Takes up to a minute: the phones have to find each other first. */
    private fun partnerWaits(): Boolean {
        val link = PhoneLink.of(this)
        val until = SystemClock.elapsedRealtime() + LOOK_FOR_MS
        while (!stopped && !onScreen && SystemClock.elapsedRealtime() < until) {
            val state = link.state() as? LinkState.Paired ?: return false
            if (PartnersTv.waits(this)) return true
            if (state.reach != Reach.OFFLINE) {
                val clientId = getSharedPreferences("ketchi", MODE_PRIVATE).getString("clientId", null) ?: return false
                val plan = (lookAtPlan(state.address, state.room, clientId) as? PlanResult.Known)?.plan
                if (plan != null) DateWidget.keep(this, plan.date) // they may have picked another one
                if (plan?.watching == true) {
                    Thread.sleep(MAIL_MS) // messages may be on their way too
                    return true
                }
            }
            Thread.sleep(3_000)
        }
        return false
    }

    private fun tellMessage(letter: Letter) {
        val words = when (letter.kind) {
            Letter.SAY -> Hearts.plain(letter.text)
            Letter.VOICE -> getString(R.string.voice_arrived)
            else -> return
        }
        val notices = getSystemService(NotificationManager::class.java)
        notices.createNotificationChannel(
            NotificationChannel(MESSAGES, getString(R.string.message_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // On a locked phone that hides private notices, only that there is one.
        val hidden = NotificationCompat.Builder(this, MESSAGES)
            .setSmallIcon(R.drawable.heart_small)
            .setContentTitle(getString(R.string.message_hidden))
            .build()
        val notice = NotificationCompat.Builder(this, MESSAGES)
            .setSmallIcon(R.drawable.heart_small)
            .setColor(getColor(R.color.heart))
            .setContentTitle(Hearts.plain(getString(R.string.message_title)))
            .setContentText(words)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(hidden)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        notices.notify(letter.id.hashCode(), notice)
    }

    private fun tell() {
        val prefs = getSharedPreferences("ketchi", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("toldWaiting", 0) < TELL_AGAIN_MS) return
        prefs.edit().putLong("toldWaiting", now).apply()
        val notices = getSystemService(NotificationManager::class.java)
        notices.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.waiting_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notice = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.heart_small)
            .setColor(getColor(R.color.heart))
            .setContentTitle(Hearts.plain(getString(R.string.waiting_title)))
            .setContentText(getString(R.string.waiting_text))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        notices.notify(NOTICE, notice)
    }

    companion object {
        private const val JOB = 7
        private const val NOTICE = 7
        private const val CHANNEL = "waiting"
        private const val MESSAGES = "messages"
        private const val AHEAD_MS = 8 * 60_000L
        private const val MAIL_MS = 5_000L
        private const val EVERY_MS = 15 * 60_000L
        private const val LOOK_FOR_MS = 50_000L
        private const val TELL_AGAIN_MS = 40 * 60_000L

        /** KetChi is open, and shows the partner there. */
        @Volatile
        var onScreen = false

        /** Starts with the first pairing and goes on after a restart of the phone. */
        fun keepGoing(context: Context, paired: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!paired) return jobs.cancel(JOB)
            if (jobs.getPendingJob(JOB) != null) return
            val job = JobInfo.Builder(JOB, ComponentName(context, WaitingCheck::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(EVERY_MS)
                .setPersisted(true)
                .build()
            jobs.schedule(job)
        }

        fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancelAll()

        fun mayTell(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}
