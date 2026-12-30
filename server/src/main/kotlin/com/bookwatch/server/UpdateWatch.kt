package com.bookwatch.server

import com.bookwatch.shared.sync.Release
import com.bookwatch.shared.sync.UpdateInfo
import com.bookwatch.shared.sync.Updates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory

/**
 * Asks GitHub for new versions, at most once a day, and only when someone in charge of the server has its page open.
 * The switch in the settings turns that off; the button there still asks. UPDATE_CHECK=off keeps it from ever asking.
 */
class UpdateWatch(private val enabled: Boolean, private val now: () -> Long = System::currentTimeMillis, private val fetch: suspend () -> List<Release>) {
    private val log = LoggerFactory.getLogger("bookwatch.updates")
    private val versions = Updates.changelog(UpdateWatch::class.java.getResource(Updates.CHANGELOG)?.readText().orEmpty())
    private val one = Mutex()
    private var next = 0L
    private var newer = emptyList<Release>()
    private var problem: String? = null

    /** [ask] is false for people who couldn't update the server anyway; [force] is the button in the settings; [auto] is the switch there. */
    suspend fun info(ask: Boolean, force: Boolean, auto: Boolean = true): UpdateInfo {
        if (!enabled || !ask) return UpdateInfo(VERSION, versions, emptyList(), false, false, null)
        if (!auto && !force) return UpdateInfo(VERSION, versions, emptyList(), true, false, null)
        return one.withLock {
            if (force || now() >= next) try {
                newer = Updates.newer(withTimeout(10_000) { fetch() }, VERSION)
                problem = null
                next = now() + DAY
            } catch (e: Exception) {
                if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                log.info("Couldn't look for a new version: {}", e.toString())
                problem = "GitHub can't be reached from this server right now."
                next = now() + HOUR
            }
            UpdateInfo(VERSION, versions, newer, true, auto, problem)
        }
    }

    private companion object { const val HOUR = 3_600_000L; const val DAY = 24 * HOUR }
}
