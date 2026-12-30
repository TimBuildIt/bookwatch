package com.bookwatch.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.access.Role
import com.bookwatch.shared.domain.Books as PhoneBooks
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveConnection
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.Api
import com.bookwatch.shared.sync.FileVault
import com.bookwatch.shared.sync.Invite
import com.bookwatch.shared.sync.InviteRequest
import com.bookwatch.shared.sync.JoinRequest
import com.bookwatch.shared.sync.KeepRules
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.NewCompany
import com.bookwatch.shared.sync.PushRequest
import com.bookwatch.shared.sync.PushResponse
import com.bookwatch.shared.sync.PushRow
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SetupRequest
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.addFile
import com.bookwatch.shared.sync.saveKeepRules
import com.bookwatch.shared.sync.toJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccessTest : Bench() {
    /** An employee doesn't see the price of a mile, so the server fills it in, for the unit they entered. */
    @Test
    fun anEmployeesTripGetsThePriceForItsUnit() {
        val shop = Shop()
        val a = shop.owner
        a.store.save(a.store.get(Tables.company, shop.company)!!.apply { mileagePrice = 7_000 })
        a.books.setUnits(shop.company, Units.Metric)
        a.sync(shop.company)
        val (e, _) = shop.hire("eddie", Role.TimeOnly.access)
        fun trip(hoursAgo: Int, unit: String?) = Tables.timeEntry.new(shop.company) {
            memberId = e.store.link(shop.company)!!.memberId; startAt = System.currentTimeMillis() - hoursAgo * 3_600_000L; endAt = startAt + 60_000; mileageTenths = 100
            mileageUnit = unit ?: Units.of(e.store.get(Tables.company, shop.company)).distance
            e.time.assign(this, null, null); e.store.save(this)
        }
        val now = trip(3, null); val older = trip(5, "mi")
        e.sync(shop.company); a.sync(shop.company)
        assertEquals("km" to 4_350L, a.store.get(Tables.timeEntry, now.id)!!.let { it.mileageUnit to it.mileagePrice })
        assertEquals("mi" to 7_001L, a.store.get(Tables.timeEntry, older.id)!!.let { it.mileageUnit to it.mileagePrice })
    }

    @Test
    fun anEmployeeOnlyGetsWhatTheyMay() {
        val shop = Shop()
        val a = shop.owner
        val rate = Tables.rate.new(shop.company) { name = "Std"; hourlyCents = 7500 }
        val acme = Tables.party.new(shop.company) { name = "Acme"; isCustomer = true; phone = "secret" }
        a.store.save(rate, acme)
        a.store.save(a.store.get(Tables.company, shop.company)!!.apply { rateId = rate.id })
        val job = a.documents.new(shop.company, DocType.WORK_ORDER) { partyId = acme.id; title = "Roof"; notes = "private" }
        a.documents.save(job, listOf(Tables.line.new(shop.company) { description = "Shingles"; unitPrice = 500_000; recalculate() }))
        a.books.save(Tables.txn.new(shop.company) { date = todayIso(); amountCents = 999; accountId = a.store.list(Tables.moneyAccount)[0].id }, emptyList())
        a.sync(shop.company)

        val (e, session) = shop.hire("eddie", Role.TimeOnly.access)
        assertEquals("Acme" to "", e.store.get(Tables.party, acme.id)!!.let { it.name to it.phone })
        val seen = e.store.get(Tables.document, job.id)!!
        assertEquals(listOf("Roof", "", 0L), listOf(seen.title, seen.notes, seen.totalCents))
        listOf(Tables.line, Tables.txn, Tables.moneyAccount, Tables.rate, Tables.category).forEach { assertEquals(0, e.store.list(it).size, it.name) }
        assertTrue(e.store.list(Tables.member).filter { it.id != e.store.link(shop.company)!!.memberId }.all { it.access == "" })

        // Their time arrives with the owner's rate on it, which they never see.
        assertFailsWith<BookException> { e.time.punchIn(shop.company, null) }
        e.time.punchIn(shop.company, job.id, at = System.currentTimeMillis() - 3_600_000)
        val worked = e.time.punchOut()
        e.sync(shop.company); a.sync(shop.company)
        assertEquals(7500, a.store.get(Tables.timeEntry, worked.id)!!.rateCents)
        assertNull(e.store.get(Tables.timeEntry, worked.id)!!.rateCents)

        // A tampered app gets refused and nothing is lost on the phone.
        val forged = Tables.txn.new(shop.company) { date = todayIso(); amountCents = 1_000_000 }
        val notMine = Tables.timeEntry.new(shop.company) { memberId = a.store.link(shop.company)!!.memberId; startAt = 1; endAt = 2 }
        val promote = e.store.get(Tables.member, e.store.link(shop.company)!!.memberId)!!.apply { access = Role.Owner.access }
        e.store.save(forged, notMine, promote)
        e.sync(shop.company)
        assertEquals(3, e.store.refused(shop.company).size)
        a.sync(shop.company)
        assertNull(a.store.get(Tables.txn, forged.id))
        assertNull(a.store.get(Tables.timeEntry, notMine.id))
        assertEquals("time=own", a.store.get(Tables.member, promote.id)!!.access)

        // Another company's id gets nowhere.
        assertEquals(403, assertFailsWith<ServerException> { runBlocking { e.api(session).post("/companies/${newId()}/push", PushRequest.serializer(), PushRequest("d", emptyList()), PushResponse.serializer()) } }.status)

        // The job is finished: it leaves their list. Fired: access ends at once.
        a.store.save(a.store.get(Tables.document, job.id)!!.apply { status = "cancelled" }); a.sync(shop.company); e.sync(shop.company)
        assertEquals(0, e.store.list(Tables.document).size)
        a.store.save(a.store.get(Tables.member, promote.id)!!.apply { active = false }); a.sync(shop.company)
        assertEquals(403, assertFailsWith<ServerException> { e.sync(shop.company) }.status)
        assertEquals("You don't have access to this company.", e.store.link(shop.company)!!.problem)
    }

    @Test
    fun aSaleTicksCustomerForThoseWhoCantChangeContacts() {
        val shop = Shop()
        val a = shop.owner
        val acme = Tables.party.new(shop.company) { name = "Acme" }
        a.store.save(acme); a.sync(shop.company)
        val (e, _) = shop.hire("eddie", Role.Field.access)
        val job = e.documents.new(shop.company, DocType.WORK_ORDER) { partyId = acme.id; title = "Roof"; poNumber = "77" }
        e.documents.save(job, emptyList())
        e.sync(shop.company)
        assertEquals(0, e.store.refused(shop.company).size)
        a.sync(shop.company)
        assertEquals(listOf(true, false), a.store.get(Tables.party, acme.id)!!.let { listOf(it.isCustomer, it.isSupplier) })
        assertEquals("77", a.store.get(Tables.document, job.id)!!.poNumber)
        // Unticked by hand, it stays that way until the next sale.
        a.store.save(a.store.get(Tables.party, acme.id)!!.apply { isCustomer = false }); a.sync(shop.company); e.sync(shop.company)
        e.documents.save(e.store.get(Tables.document, job.id)!!.apply { title = "New roof" }, emptyList()); e.sync(shop.company); a.sync(shop.company)
        assertEquals(false, a.store.get(Tables.party, acme.id)!!.isCustomer)
        // Someone who only records time gets neither the vehicle nor the purchase order.
        val (t, _) = shop.hire("tina", Role.TimeOnly.access)
        assertEquals("", t.store.get(Tables.document, job.id)!!.poNumber)
    }

    @Test
    fun morePermissionsBringMoreAndTheLastOwnerStays() {
        val shop = Shop()
        val a = shop.owner
        val acme = Tables.party.new(shop.company) { name = "Acme"; phone = "123" }
        a.store.save(acme); a.sync(shop.company)
        val (e, _) = shop.hire("eddie", Role.TimeOnly.access)
        assertEquals("", e.store.get(Tables.party, acme.id)!!.phone)
        val seat = e.store.link(shop.company)!!.memberId!!
        a.sync(shop.company)
        a.store.save(a.store.get(Tables.member, seat)!!.apply { access = Role.Office.access }); a.sync(shop.company)
        e.sync(shop.company)
        assertEquals("123", e.store.get(Tables.party, acme.id)!!.phone)
        assertTrue(e.store.list(Tables.moneyAccount).isNotEmpty())
        a.store.save(a.store.get(Tables.member, seat)!!.apply { access = Role.TimeOnly.access }); a.sync(shop.company)
        e.sync(shop.company)
        assertEquals(0, e.store.list(Tables.moneyAccount).size)
        val me = a.store.link(shop.company)!!.memberId!!
        a.store.save(a.store.get(Tables.member, me)!!.apply { access = "time=own" }); a.sync(shop.company)
        assertEquals("Someone has to stay in charge of the company.", a.store.refused(shop.company).single().second)
    }

    /** Tasks reach whoever puts time on them, without their price; the time still gets the task's rate. */
    @Test
    fun anEmployeePutsTimeOnATask() {
        val shop = Shop(); val a = shop.owner
        val usual = Tables.rate.new(shop.company) { name = "Std"; hourlyCents = 5000 }
        val special = Tables.rate.new(shop.company) { name = "Electrician"; hourlyCents = 9000 }
        a.store.save(usual, special)
        a.store.save(a.store.get(Tables.company, shop.company)!!.apply { rateId = usual.id })
        val job = a.documents.new(shop.company, DocType.WORK_ORDER) { title = "Addition" }
        a.documents.save(job, emptyList())
        val task = a.documents.addTask(job, "Electrical").apply { rateId = special.id; notes = "private" }
        a.store.save(task)
        a.sync(shop.company)
        assertEquals(0, a.store.refused(shop.company).size)

        val (e, _) = shop.hire("eddie", Role.TimeOnly.access)
        val seen = e.store.get(Tables.task, task.id)!!
        assertEquals(listOf("Electrical", null, ""), listOf(seen.name, seen.rateId, seen.notes))
        e.time.punchIn(shop.company, job.id, task.id, at = System.currentTimeMillis() - 3_600_000)
        val worked = e.time.punchOut()
        // They can't make or change one.
        val forged = Tables.task.new(shop.company) { documentId = job.id; name = "Mine" }
        e.store.save(forged, seen.apply { name = "Plumbing" })
        e.sync(shop.company); a.sync(shop.company)
        assertEquals(2, e.store.refused(shop.company).size)
        assertEquals("Electrical", a.store.get(Tables.task, task.id)!!.name)
        assertNull(a.store.get(Tables.task, forged.id))
        a.store.get(Tables.timeEntry, worked.id)!!.let { assertEquals(task.id to 9000L, it.taskId to it.rateCents) }

        // A field worker may; on another work order the task means nothing.
        val (f, _) = shop.hire("fay", Role.Field.access)
        val made = f.documents.addTask(f.store.get(Tables.document, job.id)!!, "Mechanical")
        f.sync(shop.company); a.sync(shop.company)
        assertEquals("Mechanical", a.store.get(Tables.task, made.id)!!.name)
        a.documents.delete(a.documents.new(shop.company, DocType.WORK_ORDER) { title = "B" }.also { b -> a.documents.save(b, emptyList()); a.documents.addTask(b, "Gone") })
        a.sync(shop.company); f.sync(shop.company)
        assertEquals(listOf("Electrical", "Mechanical"), f.store.list(Tables.task).map { it.name }.sorted())
    }

    @Test
    fun guessingIsSlowedDownAndSetupWorksOnce() {
        val (server, url) = start()
        val p = Phone(url)
        runBlocking {
            assertEquals(403, assertFailsWith<ServerException> { Api(http, url, "").post("/setup", SetupRequest.serializer(), SetupRequest("WRONG", "x1", "12345678", "x"), Session.serializer()) }.status)
        }
        setup(server, p)
        runBlocking {
            assertEquals(409, assertFailsWith<ServerException> { Api(http, url, "").post("/setup", SetupRequest.serializer(), SetupRequest(server.auth.setupCode, "x1", "12345678", "x"), Session.serializer()) }.status)
            suspend fun login(pw: String) = Api(http, url, "").post("/login", LoginRequest.serializer(), LoginRequest("owner", pw, "d"), Session.serializer())
            repeat(10) { assertEquals(401, assertFailsWith<ServerException> { login("wrong$it") }.status) }
            assertEquals(429, assertFailsWith<ServerException> { login("correct horse") }.status)
        }
    }

}
