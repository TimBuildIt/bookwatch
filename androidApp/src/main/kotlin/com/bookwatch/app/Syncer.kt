package com.bookwatch.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.bookwatch.shared.domain.addDays
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.links
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.unsent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Decides when to sync. Never on a timer of our own: Android runs the work a few seconds after something changed, when
 * the app opens and a few times a day, and only while there is a network. A server that doesn't answer is tried again
 * after half a minute, then one, two, four … and after a handful of times not until something changes or the next of the
 * daily runs, so a phone away from a server at home doesn't keep its radio busy.
 */
class Syncer(private val core: Core) {
    private val work by lazy { WorkManager.getInstance(core.app) }
    private val busy = Mutex()
    val running = MutableStateFlow(false)
    private var lastOpen = 0L

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun start() {
        val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        work.enqueueUniquePeriodicWork(
            "sync-daily", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<SyncWork>(6, TimeUnit.HOURS).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()).build(),
        )
        work.enqueueUniquePeriodicWork("reminders", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<ReminderWork>(12, TimeUnit.HOURS).build())
        core.scope.launch {
            core.store.changes.debounce(4_000).collect {
                val waiting = withContext(Dispatchers.IO) { core.store.links().any { l -> l.connectionId != null && (core.store.dirty(l.companyId, 1).isNotEmpty() || core.store.number(UNSENT_FILES, l.companyId) > 0) } }
                if (waiting && !running.value) work.enqueueUniqueWork("sync-change", ExistingWorkPolicy.KEEP, request(network))
            }
        }
    }

    private fun request(network: Constraints) = OneTimeWorkRequestBuilder<SyncWork>().setConstraints(network).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()

    /** The app came to the front: look for news, but not each time someone flips between two apps. */
    fun opened() {
        val now = System.currentTimeMillis()
        if (now - lastOpen < 60_000) return
        lastOpen = now
        now()
    }

    /** Right away, on this screen's own time. Problems show on the company, not as an error here. */
    fun now(tell: Boolean = false) {
        core.scope.launch {
            val problem = withContext(Dispatchers.IO) { run() }
            if (tell) core.say(problem ?: "Up to date.")
        }
    }

    /** Brings every company up to date. Returns what went wrong, or null. */
    suspend fun run(): String? = busy.withLock {
        if (core.store.connections().isEmpty()) return null
        running.value = true
        try {
            val cm = core.app.getSystemService(ConnectivityManager::class.java)
            if (cm.activeNetwork == null) return "There is no network. Everything is saved on this phone and sent later."
            val unmetered = !cm.isActiveNetworkMetered
            var problem: String? = null
            core.store.connections().forEach { c ->
                try { core.accounts.discover(c) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    problem = Core.friendly(e)
                    // One failed knock is enough; the companies on this server would each wait for it again.
                    if (e !is ServerException) return@forEach
                }
                core.store.links().filter { it.connectionId == c.id }.forEach { l ->
                    try { core.sync.run(l.companyId, unmetered) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        Log.i("BookWatch", "Sync: ${e.message}")
                        problem = Core.friendly(e)
                    }
                }
            }
            problem
        } finally { running.value = false }
    }

    fun anythingWaiting() = core.store.links().any { core.store.unsent(it) > 0 }

    private companion object { const val UNSENT_FILES = "SELECT COUNT(*) FROM _file WHERE company_id = ? AND here = 1 AND uploaded = 0" }
}

class SyncWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val core = (applicationContext as BookWatchApp).core
        val problem = core.syncer.run()
        if (problem != null && runAttemptCount < 6 && core.syncer.anythingWaiting()) Result.retry() else Result.success()
    }
}

/** Twice a day: things that are due within a week and weren't mentioned yet. */
class ReminderWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val core = (applicationContext as BookWatchApp).core
        val allowed = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!core.settings.now.reminders || !allowed) return@withContext Result.success()
        val soon = addDays(todayIso(), 7)
        val due = core.reminders.all(core.companies()).filter { it.overdue || (it.dueOn ?: "9") <= soon }
        val told = core.store.meta("reminded").orEmpty().split('\n').toSet()
        fun key(r: com.bookwatch.shared.domain.Reminder) = "${r.id}|${r.title}|${r.dueOn}|${r.overdue}"
        val fresh = due.filter { key(it) !in told }
        core.store.setMeta("reminded", due.joinToString("\n", transform = ::key))
        if (fresh.isNotEmpty()) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Service, inspection, insurance, unpaid invoices and low stock" })
            val open = PendingIntent.getActivity(applicationContext, 10, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val lines = fresh.take(6).map { "${it.title}: ${it.detail}" }
            manager.notify(
                2,
                Notification.Builder(applicationContext, "reminders").setSmallIcon(R.drawable.ic_stat_timer).setContentTitle(if (fresh.size == 1) fresh[0].title else "${fresh.size} things coming up")
                    .setContentText(if (fresh.size == 1) fresh[0].detail else lines[0]).setStyle(Notification.InboxStyle().also { s -> lines.forEach(s::addLine) }).setContentIntent(open).setAutoCancel(true).build(),
            )
        }
        Result.success()
    }
}
