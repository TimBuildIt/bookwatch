package com.bookwatch.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.bookwatch.app.ui.Fmt
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.TimePause
import com.bookwatch.shared.time.formatHm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.milliseconds

/**
 * A notification that stays while the timer runs, with Pause, Stop and Stop & edit. The system counts the time, so the
 * app doesn't wake up for it; it only changes when the running entry does.
 */
class TimerNotifier(private val context: Context, private val core: Core) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private class Running(val entry: TimeEntry, val pauses: List<TimePause>, val work: String)

    fun start() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Running timer", NotificationManager.IMPORTANCE_LOW).apply { description = "Shows the running timer with Pause and Stop buttons"; setShowBadge(false) })
        core.scope.launch {
            val running = core.store.watch("time_entry", "time_pause", "document", "task", "party", on = Dispatchers.IO) {
                core.time.running()?.let { e ->
                    val order = core.store.get(Tables.document, e.workOrderId)
                    Running(e, core.time.pauses(e.id), listOfNotNull(core.store.get(Tables.party, e.partyId)?.name, order?.let { "${it.number} ${it.title}".trim() }, core.store.get(Tables.task, e.taskId)?.name).joinToString(" · ").ifEmpty { core.store.get(Tables.company, e.companyId)?.name ?: "Working" })
                }
            }
            combine(running, core.settings.settings.map { it.timerNotification }.distinctUntilChanged()) { r, on -> r.takeIf { on } }.collect { if (it == null) manager.cancel(ID) else show(it) }
        }
    }

    private fun show(r: Running) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val now = System.currentTimeMillis()
        val paused = r.pauses.any { it.endAt == null }
        val off = r.pauses.sumOf { (it.endAt ?: now) - it.startAt } + r.entry.breakMinutes * 60_000
        val worked = (now - r.entry.startAt - off).coerceAtLeast(0)
        val details = buildString {
            append("Started ").append(Fmt.time(Instant.fromEpochMilliseconds(r.entry.startAt).toLocalDateTime(TimeZone.currentSystemDefault()).time))
            if (paused) append(" · On a break, ${worked.milliseconds.formatHm()} worked") else if (off > 0) append(" · Break ${off.milliseconds.formatHm()}")
        }
        val views = RemoteViews(context.packageName, R.layout.notification_timer).apply {
            setTextViewText(R.id.title, r.work)
            setTextViewText(R.id.details, details)
            setChronometer(R.id.worked, SystemClock.elapsedRealtime() - worked, null, !paused)
            setImageViewResource(R.id.pause, if (paused) R.drawable.ic_notif_play else R.drawable.ic_notif_pause)
            setContentDescription(R.id.pause, if (paused) "Resume" else "Pause")
            setOnClickPendingIntent(R.id.pause, broadcast(PAUSE, 1))
            setOnClickPendingIntent(R.id.stop, broadcast(STOP, 2))
            setOnClickPendingIntent(R.id.stop_edit, open(3, STOP_EDIT))
        }
        manager.notify(
            ID,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_timer).setContentTitle(r.work).setContentText(details).setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(views).setCustomBigContentView(views).setContentIntent(open(0, null)).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setCategory(Notification.CATEGORY_STOPWATCH).setVisibility(Notification.VISIBILITY_PUBLIC).build(),
        )
    }

    private fun broadcast(action: String, code: Int) = PendingIntent.getBroadcast(context, code, Intent(context, TimerActionReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun open(code: Int, action: String?) = PendingIntent.getActivity(context, code, Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        private const val CHANNEL = "timer"
        private const val ID = 1
        const val PAUSE = "com.bookwatch.app.PAUSE"
        const val STOP = "com.bookwatch.app.STOP"
        const val STOP_EDIT = "com.bookwatch.app.STOP_EDIT"
    }
}

class TimerActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val core = (context.applicationContext as BookWatchApp).core
        val pending = goAsync()
        core.scope.launch {
            try {
                withContext(Dispatchers.IO) { if (intent.action == TimerNotifier.STOP) core.time.punchOut() else core.time.pauseOrResume() }
            } catch (e: Exception) { core.say(Core.friendly(e)) } finally { pending.finish() }
        }
    }
}
