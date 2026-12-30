package com.bookwatch.app

import android.app.Application
import android.util.Log
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.Billing
import com.bookwatch.shared.domain.Books
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.Reminders
import com.bookwatch.shared.domain.Reports
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.time.Periods
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import java.util.concurrent.TimeUnit

class BookWatchApp : Application() {
    lateinit var core: Core
        private set

    override fun onCreate() {
        super.onCreate()
        core = Core(this)
        core.start()
    }
}

/** Everything the screens and background work share. */
class Core(val app: Application) {
    val settings = SettingsStore(app)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // The store makes and updates its own tables, so there is nothing for the driver to do.
    private val nothing = object : SqlSchema<QueryResult.Value<Unit>> {
        override val version = 1L
        override fun create(driver: SqlDriver) = QueryResult.Value(Unit)
        override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: app.cash.sqldelight.db.AfterVersion) = QueryResult.Value(Unit)
    }
    val store = Store(AndroidSqliteDriver(nothing, app, "bookwatch.db"))
    val documents = Documents(store) { todayIso() }
    val time = TimeBook(store)
    val billing = Billing(store, documents, time)
    val books = Books(store, documents) { todayIso() }
    val reports = Reports(store, time)
    val reminders = Reminders(store, books, documents) { todayIso() }
    val deleting = com.bookwatch.shared.domain.Deleting(store, documents, books, time)
    /** Deletes what can be, and says what couldn't: one record that is in use doesn't keep the others. */
    fun deleteAll(list: List<com.bookwatch.shared.schema.Entity>) = act({ problems: List<String> -> if (problems.isNotEmpty()) say(problems.take(2).joinToString(" ") + if (problems.size > 2) " And ${problems.size - 2} more." else "") }) { deleting.all(list) }
    val periods get() = Periods(TimeZone.currentSystemDefault(), settings.now.firstDayOfWeek)

    val device = Device(app)
    val vault = Vault(app)
    val http = HttpClient(OkHttp) {
        followRedirects = false // A login must never be passed on to another address.
        engine { config { connectTimeout(12, TimeUnit.SECONDS); readTimeout(90, TimeUnit.SECONDS); writeTimeout(90, TimeUnit.SECONDS) } }
    }
    val sync = Sync(store, http, device.id, device::token, vault)
    val syncer = Syncer(this)
    val accounts = com.bookwatch.shared.sync.Accounts(store, http, sync, device, vault) { syncer.now() }
    val reader = Reader(this)

    /** Short messages for the bar at the bottom. */
    private val said = Channel<String>(4, BufferOverflow.DROP_OLDEST)
    val messages = said.receiveAsFlow()
    fun say(text: String) { said.trySend(text) }

    fun start() {
        syncer.start()
        TimerNotifier(app, this).start()
    }

    /** Runs [work] away from the screen; [then] continues on it, only if the work succeeded. */
    fun <R> act(then: (R) -> Unit = {}, work: suspend () -> R) {
        scope.launch {
            try {
                then(withContext(Dispatchers.IO) { work() })
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Log.w("BookWatch", "Failed", e)
                say(friendly(e))
            }
        }
    }

    fun companies(): List<String> = store.links().map { it.companyId }
    fun can(company: String?, area: Area, edit: Boolean = true): Boolean {
        val a = company?.let(store::link)?.accessRules() ?: return false
        return if (edit) a.edit(area) else a.view(area)
    }

    companion object {
        fun friendly(e: Throwable): String = when (e) {
            is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "The server can't be reached right now."
            is javax.net.ssl.SSLException -> "The server's certificate isn't trusted by this phone."
            is java.io.IOException -> "The connection failed. ${e.message.orEmpty()}".trim()
            else -> e.message ?: "Something went wrong."
        }
    }
}
