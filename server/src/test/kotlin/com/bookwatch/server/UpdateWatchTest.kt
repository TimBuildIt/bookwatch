package com.bookwatch.server

import com.bookwatch.shared.sync.Release
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.UpdateInfo
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class UpdateWatchTest : Bench() {
    /** With the switch off, reading the settings page asks nobody, so this needs no network. */
    @Test
    fun onlyWhoeverIsInChargeOfTheServerTurnsItOff() = runBlocking<Unit> {
        val shop = Shop(); val (worker, theirs) = shop.hire("eddie", "time=own")
        suspend fun set(s: Session, auto: Boolean) = http.put("${shop.owner.url}/api/v1/updates") { header("Authorization", "Bearer ${s.token}"); setBody("{\"auto\":$auto}") }.status.value
        assertEquals(403, set(theirs, false))
        assertEquals(200, set(shop.session, false))
        val info = shop.owner.api(shop.session).get("/updates", UpdateInfo.serializer())
        assertEquals(true to false, info.checks to info.auto)
        assertEquals(false, worker.api(theirs).get("/updates", UpdateInfo.serializer()).checks)
        assertEquals("off", shop.server.first.db.setting("update_check"))
        assertEquals(200, set(shop.session, true))
        assertEquals("on", shop.server.first.db.setting("update_check"))
    }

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
    fun theSwitchStopsTheDailyQuestionButNotTheButton() = runBlocking<Unit> {
        val w = watch()
        val quiet = w.info(ask = true, force = false, auto = false)
        assertEquals(0, asked); assertEquals(true, quiet.checks); assertEquals(false, quiet.auto)
        assertEquals("99.0.0", w.info(ask = true, force = true, auto = false).newer.single().version)
        // What the button found isn't announced on Home either.
        assertEquals(emptyList(), w.info(ask = true, force = false, auto = false).newer)
        assertEquals(1, asked)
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
