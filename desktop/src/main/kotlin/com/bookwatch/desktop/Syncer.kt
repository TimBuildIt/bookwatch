package com.bookwatch.desktop

import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.links
import com.bookwatch.shared.sync.Accounts
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.unsent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides when to sync, like the phone: a moment after something changed, when the window comes to the front, and a few
 * times a day. A server that doesn't answer is tried again after half a minute, then one, two, four … and after a
 * handful of times not until one of those happens. Without a server it does nothing at all.
 */
class Syncer(private val store: Store, private val sync: Sync, private val accounts: () -> Accounts, private val news: () -> Unit) {
    private val log = LoggerFactory.getLogger("bookwatch.sync")
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val busy = Mutex()
    private val away = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var looked = 0L

    fun away(company: String) = company in away
    fun now() { wake.trySend(Unit) }

    /** The window came to the front: look for news, but not each time someone flips between two windows. */
    fun opened() { if (System.currentTimeMillis() - looked > 60_000) now() }

    fun start(scope: CoroutineScope) = scope.launch {
        var failed = 0
        while (true) {
            val pause = if (failed in 1..6 && store.links().any { store.unsent(it) > 0 }) 30_000L shl (failed - 1) else 6 * 3_600_000L
            if (withTimeoutOrNull(pause) { wake.receive() } != null) { failed = 0; delay(1_000) }
            failed = try { if (run() == null) 0 else failed + 1 } catch (e: CancellationException) { throw e } catch (e: Exception) { log.warn("Sync failed", e); failed + 1 }
        }
    }

    private fun state() = store.links().map { listOf(it.companyId, it.cursor, it.access, it.problem, it.companyId in away, store.refused(it.companyId).size) }

    /** Brings every company up to date. Returns what went wrong, or null. */
    suspend fun run(): String? = busy.withLock {
        looked = System.currentTimeMillis()
        if (store.connections().isEmpty()) return null
        val before = state()
        var problem: String? = null
        store.connections().forEach { c ->
            try { accounts().discover(c) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                problem = friendly(e)
                if (e !is ServerException) { store.links().filter { it.connectionId == c.id }.forEach { away += it.companyId }; return@forEach }
            }
            store.links().filter { it.connectionId == c.id }.forEach { l ->
                try { sync.run(l.companyId, heavy = true); away -= l.companyId } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    log.info("Couldn't bring {} up to date: {}", l.companyId, e.toString())
                    if (e is ServerException) away -= l.companyId else away += l.companyId
                    problem = friendly(e)
                }
            }
        }
        if (state() != before) news()
        problem
    }
}

fun friendly(e: Throwable): String = when (e) {
    is ServerException -> e.message!!
    is javax.net.ssl.SSLException -> "The server's certificate isn't trusted by this computer."
    is java.io.IOException, is java.nio.channels.UnresolvedAddressException -> "The server can't be reached right now."
    else -> e.message ?: "Something went wrong."
}
