package com.bookwatch.server

import com.bookwatch.shared.sync.Release
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class UpdateWatchTest {
    private var asked = 0
    private var clock = 1_000_000L
    private var out = listOf("99.0.0", VERSION, "0.1.0")
    private var offline = false
    private fun watch(enabled: Boolean = true) = UpdateWatch(enabled, { clock }) { asked++; if (offline) throw IOException("offline"); out.map { Release(it, listOf("New")) } }

    @Test
    fun githubIsAskedOnceADay() = runBlocking<Unit> {
        val w = watch()
        repeat(3) { assertEquals(listOf("99.0.0"), w.info(ask = true, force = false).newer.map { it.version }) }
        assertEquals(1, asked)
        w.info(ask = true, force = true)
        assertEquals(2, asked)
        clock += 25 * 3_600_000
        w.info(ask = true, force = false)
        assertEquals(3, asked)
    }

    @Test
    fun nobodyAsksForPeopleWhoCantUpdateOrWhenItIsOff() = runBlocking<Unit> {
        assertEquals(emptyList(), watch().info(ask = false, force = true).newer)
        val off = watch(enabled = false).info(ask = true, force = true)
        assertEquals(false, off.checks)
        // The changelog is there all the same, and starts with this version.
        assertEquals(VERSION, off.versions.first().version)
        assertEquals(0, asked)
    }

    @Test
    fun beingOfflineIsSaidAndNotRepeatedEveryTime() = runBlocking<Unit> {
        val w = watch(); w.info(ask = true, force = false)
        offline = true; clock += 25 * 3_600_000
        val r = w.info(ask = true, force = false)
        assertNotNull(r.problem); assertEquals("99.0.0", r.newer.single().version)
        w.info(ask = true, force = false)
        assertEquals(2, asked)
        offline = false; clock += 2 * 3_600_000
        assertNull(w.info(ask = true, force = false).problem)
    }
}
