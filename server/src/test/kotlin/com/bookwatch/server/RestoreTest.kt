package com.bookwatch.server

import com.bookwatch.shared.access.Role
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.Api
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.addFile
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The server is put back to a backup that lacks the latest changes. */
class RestoreTest : Bench() {
    @Test fun theBackupIsBehindThePhones() = restored(0)

    /** Otherwise the container only ever shows "starting" and nobody knows why. */
    @Test fun aDatabaseThatDoesntAnswerIsExplained() {
        fun trouble(url: String) = databaseTrouble(kotlin.test.assertFailsWith<Exception> { java.sql.DriverManager.getConnection(url, "bookwatch", "x") }, url)
        val free = java.net.ServerSocket(0).use { it.localPort }
        kotlin.test.assertContains(trouble("jdbc:postgresql://localhost:$free/bookwatch"), "can't be reached")
        val wrong = com.zaxxer.hikari.pool.HikariPool.PoolInitializationException(org.postgresql.util.PSQLException("password authentication failed", org.postgresql.util.PSQLState.INVALID_PASSWORD))
        kotlin.test.assertContains(databaseTrouble(wrong, ""), "refused the password")
    }

    @Test fun theLogSaysWhereToOpenIt() {
        assertEquals("Open BookWatch in a browser at http://192.168.1.20:30080", whereToOpen(" http://192.168.1.20:30080 ", 8080))
        listOf(null, "").forEach { kotlin.test.assertContains(whereToOpen(it, 8080), "http://YOUR-SERVER-IP:8080 ") }
    }

    /** A new version of the server starts on the database of an older one and adds what is missing. */
    @Test fun aDatabaseFromTheFirstVersionIsBroughtUpToDate() {
        val shop = Shop()
        val state = Tables.taxRate.new(shop.company) { name = "State"; percent = 6000 }
        shop.owner.store.save(state); shop.owner.sync(shop.company)
        shop.server.first.db.tx { c ->
            listOf("company" to "units", "company" to "accounting", "time_entry" to "mileage_unit", "asset_event" to "fuel_unit", "company" to "closed_years", "party" to "tax_rate_id", "tax_rate" to "tax_materials", "tax_rate" to "tax_labor", "tax_rate" to "tax_purchases", "tax_rate" to "tax_mileage")
                .forEach { (table, column) -> c.run("ALTER TABLE $table DROP COLUMN $column") }
        }
        val (_, url) = start(backup = shop.server.first.backup())
        val p = Phone(url)
        p.signIn(runBlocking { Api(http, url, "").post("/login", LoginRequest.serializer(), LoginRequest("owner", "correct horse", p.device), Session.serializer()) })
        p.sync(shop.company)
        val t = p.store.get(Tables.taxRate, state.id)!!
        assertEquals(listOf(6000L, true, false, false, false), listOf(t.percent, t.taxMaterials, t.taxLabor, t.taxPurchases, t.taxMileage))
        p.store.save(t.apply { taxLabor = true }); p.sync(shop.company)
        assertEquals(0, p.store.dirtyCount(shop.company))
    }

    /** By the time the phones come back, the restored server has counted past the number they had got to. */
    @Test fun theRestoredServerHasMovedOn() = restored(40)

    private fun restored(since: Int) {
        val now = System.currentTimeMillis()
        val shop = Shop()
        val a = shop.owner
        val b = shop.ownerPhone()
        val (worker, _) = shop.hire("Wes", Role.TimeOnly.access)
        val old = Tables.party.new(shop.company) { name = "Before"; isCustomer = true }
        val gone = Tables.party.new(shop.company) { name = "Deleted later" }
        a.store.save(old, gone); a.sync(shop.company); b.sync(shop.company)

        val backup = shop.server.first.backup()
        a.store.save(a.store.get(Tables.party, old.id)!!.apply { name = "After" })
        a.store.delete(gone)
        val new = Tables.party.new(shop.company) { name = "New" }
        val picture = Tables.attachment.new(shop.company) { ownerTable = "party"; ownerId = new.id; name = "a.jpg"; mime = "image/jpeg"; sha256 = Auth.sha("abc"); size = 3 }
        a.store.save(new, picture)
        runBlocking { a.store.addFile(a, shop.company, picture.id, "abc".encodeToByteArray()) }
        a.sync(shop.company); b.sync(shop.company)
        val me = worker.store.list(Tables.member).first { it.name == "Wes" }
        val hours = Tables.timeEntry.new(shop.company) { memberId = me.id; startAt = now - 3_600_000; endAt = now }
        worker.store.save(hours); worker.sync(shop.company)
        // Not sent yet when the server goes away.
        b.store.save(b.store.get(Tables.party, new.id)!!.apply { phone = "555" })

        val (_, url) = start(backup = backup)
        listOf(a, b, worker).forEach { it.moveTo(url) }
        val c = Phone(url)
        c.signIn(runBlocking { Api(http, url, "").post("/login", LoginRequest.serializer(), LoginRequest("owner", "correct horse", c.device), Session.serializer()) })
        c.sync(shop.company)
        assertEquals("Before", c.store.get(Tables.party, old.id)!!.name)
        val meanwhile = (1..since).map { n -> Tables.party.new(shop.company) { name = "Meanwhile $n" }.also { c.store.save(it) } }
        c.sync(shop.company)

        listOf(worker, b, a, c, worker, b, a).forEach { it.sync(shop.company) }
        listOf(a, b, c).forEach { p ->
            assertEquals("After", p.store.get(Tables.party, old.id)!!.name)
            assertEquals("New" to "555", p.store.get(Tables.party, new.id)!!.let { it.name to it.phone })
            assertEquals(false, p.store.get(Tables.party, gone.id)!!.deletedAt == null)
            assertEquals(now, p.store.get(Tables.timeEntry, hours.id)!!.endAt)
            assertEquals(since, meanwhile.count { p.store.get(Tables.party, it.id) != null })
            assertContentEquals("abc".encodeToByteArray(), runBlocking { p.sync.open(shop.company, picture.id) })
        }
        listOf(a, b, c, worker).forEach { p ->
            assertEquals(0, p.store.dirtyCount(shop.company))
            assertEquals(0, p.store.refused(shop.company).size)
        }
        assertEquals(0, a.store.list(Tables.conflict).size)
    }
}
