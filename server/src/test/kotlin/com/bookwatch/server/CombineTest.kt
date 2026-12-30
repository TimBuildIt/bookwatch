package com.bookwatch.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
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

class CombineTest : Bench() {
    @Test
    fun twoPhonesOfOnePersonEndUpTheSame() {
        val shop = Shop()
        val a = shop.owner
        val b = shop.ownerPhone()
        assertEquals(a.store.list(Tables.category).size, b.store.list(Tables.category).size)
        assertEquals(0, a.store.dirtyCount(shop.company))
        val acme = Tables.party.new(shop.company) { name = "Acme"; isCustomer = true }
        a.store.save(acme); a.sync(shop.company); b.sync(shop.company)
        // Different columns combine.
        a.store.save(a.store.get(Tables.party, acme.id)!!.apply { phone = "111" })
        b.store.save(b.store.get(Tables.party, acme.id)!!.apply { email = "x@y.z" })
        a.sync(shop.company); b.sync(shop.company); a.sync(shop.company)
        listOf(a, b).forEach { p -> assertEquals("111" to "x@y.z", p.store.get(Tables.party, acme.id)!!.let { it.phone to it.email }) }
        assertEquals(0, a.store.list(Tables.conflict).size)
        // The same column: the later change wins even when it arrives first, and the other is kept.
        b.skew = 60_000
        b.store.save(b.store.get(Tables.party, acme.id)!!.apply { name = "Acme Later" })
        a.store.save(a.store.get(Tables.party, acme.id)!!.apply { name = "Acme Earlier" })
        b.skew = 0
        a.sync(shop.company); b.sync(shop.company); a.sync(shop.company)
        val names = listOf(a, b).map { it.store.get(Tables.party, acme.id)!!.name }
        assertEquals(1, names.toSet().size)
        val conflict = a.store.list(Tables.conflict).single()
        assertEquals(setOf("Acme Later", "Acme Earlier"), setOf(conflict.kept, conflict.lost))
        assertEquals(names[0], conflict.kept)
        // Deleting reaches the other phone.
        a.store.delete(acme); a.sync(shop.company); b.sync(shop.company)
        assertNotNull(b.store.get(Tables.party, acme.id)!!.deletedAt)
    }

    @Test
    fun aLostAnswerDoesNotChangeAnythingTwice() = runBlocking {
        val shop = Shop()
        val a = shop.owner
        val p = Tables.party.new(shop.company) { name = "Once" }
        a.store.save(p)
        val d = a.store.dirty(shop.company, 10).single()
        val push = PushRequest(a.device, listOf(PushRow("party", p.id, d.mutation, 0, p.updatedAt, toJson(Tables.party, p.values))))
        suspend fun send() = a.api(shop.session).post("/companies/${shop.company}/push", PushRequest.serializer(), push, PushResponse.serializer()).results.single()
        val first = send()
        assertNull(first.refused)
        // The answer got lost; meanwhile another phone renames it.
        val b = shop.ownerPhone()
        b.store.save(b.store.get(Tables.party, p.id)!!.apply { name = "Renamed" }); b.sync(shop.company)
        assertEquals(first.version, send().version)
        a.sync(shop.company)
        assertEquals("Renamed", a.store.get(Tables.party, p.id)!!.name)
        assertEquals(1, a.store.list(Tables.party).size)
    }

    /** Without the invoice, a phone would take the sales tax in the payment for income. */
    @Test
    fun anOldInvoicePaidThisYearStaysOnThePhone() {
        val shop = Shop()
        val a = shop.owner
        val tax = Tables.taxRate.new(shop.company) { name = "State"; percent = 10_000 }.also { a.store.save(it) }
        fun invoice(paidOn: String) = a.documents.new(shop.company, DocType.INVOICE) { date = "${year - 1}-11-01"; status = "sent" }.also {
            a.documents.setTax(it, tax.id)
            a.documents.save(it, listOf(Tables.line.new(shop.company) { description = "Deck"; unitPrice = 1_000_000; amountCents = 10_000; taxable = true }))
            a.documents.savePayment(it, a.documents.newPayment(it).apply { date = paidOn })
        }
        val late = invoice("$year-01-05"); invoice("${year - 1}-12-01")
        a.sync(shop.company)
        a.store.saveKeepRules(shop.company, KeepRules(years = 0)); a.sync(shop.company)
        val fresh = shop.ownerPhone().also { it.store.saveKeepRules(shop.company, KeepRules(years = 0)); it.sync(shop.company) }
        listOf(a, fresh).forEach { p ->
            assertEquals(listOf(late.id), p.store.list(Tables.document).map { it.id })
            val sum = com.bookwatch.shared.domain.Reports(p.store, p.time).summary(listOf(shop.company), "$year-01-01", "${year + 1}-01-01")
            assertEquals(10_000L to 1_000L, sum.income to sum.salesTax)
            assertEquals(22_000, p.books.balances(shop.company).values.sum())
        }
    }

    /** Credit from years ago can still pay a new invoice, on any device. */
    @Test
    fun oldCreditStaysOnThePhoneUntilItIsUsed() {
        val shop = Shop(); val a = shop.owner
        val who = Tables.party.new(shop.company) { name = "Acme" }.also { a.store.save(it) }
        fun invoice(on: String, cents: Long, paid: Long = 0) = a.documents.new(shop.company, DocType.INVOICE) { partyId = who.id; date = on; status = "sent" }.also {
            a.documents.save(it, listOf(Tables.line.new(shop.company) { description = "Deck"; unitPrice = cents * 100; amountCents = cents }))
            if (paid != 0L) a.documents.savePayment(it, a.documents.newPayment(it).apply { date = on; amountCents = paid })
        }
        val old = invoice("${year - 5}-06-01", 10_000, paid = 13_000); invoice("${year - 5}-07-01", 5_000, paid = 5_000)
        val now = invoice("$year-01-01", 2_000)
        a.store.saveKeepRules(shop.company, KeepRules(years = 0)); a.sync(shop.company)
        val b = shop.ownerPhone().also { it.store.saveKeepRules(shop.company, KeepRules(years = 0)); it.sync(shop.company) }
        listOf(a, b).forEach { p ->
            assertEquals(setOf(old.id, now.id), p.store.list(Tables.document).map { it.id }.toSet())
            assertEquals(3_000, p.documents.creditFor(p.store.get(Tables.document, now.id)!!))
        }
        b.documents.useCredit(b.store.get(Tables.document, now.id)!!, 2_000); b.sync(shop.company); a.sync(shop.company)
        assertEquals("paid", a.store.get(Tables.document, now.id)!!.status)
        assertEquals(listOf(2_000L), a.store.list(Tables.credit).map { it.amountCents })
        assertEquals(1_000, a.documents.creditLeft(listOf(shop.company)).sumOf { it.second })
        assertEquals(18_000, a.books.balances(shop.company).values.sum())
        // Someone without money doesn't get to see it.
        val (worker, _) = shop.hire("Tim", com.bookwatch.shared.access.Role.TimeOnly.access)
        assertEquals(0, worker.store.list(Tables.credit).size)
    }

    @Test
    fun oldRowsLeaveThePhoneButTheTotalsStay() {
        val shop = Shop()
        val a = shop.owner
        val bank = a.store.get(Tables.company, shop.company)!!.moneyAccountId!!
        val item = Tables.item.new(shop.company) { name = "Bolt" }
        a.store.save(item, Tables.stockMove.new(shop.company) { itemId = item.id; date = "${year - 5}-01-01"; qty = 10_000 })
        fun spend(date: String, cents: Long, order: String? = null) = Tables.txn.new(shop.company) { this.date = date; amountCents = cents; accountId = bank; workOrderId = order }.also { a.books.save(it, emptyList()) }
        val ancient = spend("${year - 5}-06-01", 100)
        val recent = spend("$year-01-01", 20)
        val open = a.documents.new(shop.company, DocType.WORK_ORDER) { date = "${year - 5}-02-01"; title = "Never finished" }
        a.documents.save(open, listOf(Tables.line.new(shop.company) { itemId = item.id; qty = 3000 }))
        val onOpen = spend("${year - 5}-02-02", 3, open.id)
        val done = a.documents.new(shop.company, DocType.WORK_ORDER) { date = "${year - 5}-03-01"; status = "cancelled" }
        a.documents.save(done, listOf(Tables.line.new(shop.company) { description = "x" }))
        a.store.saveKeepRules(shop.company, KeepRules(years = null)); a.sync(shop.company)

        fun check(p: Phone, vararg here: String) {
            assertEquals(-123, p.books.balances(shop.company)[bank])
            assertEquals(7000, p.books.stock(shop.company)[item.id])
            assertEquals(here.toSet(), p.store.list(Tables.txn).map { it.id }.toSet())
        }
        check(a, ancient.id, recent.id, onOpen.id)
        // A new phone only fetches this year and what's active; an old phone lets go of the rest.
        val b = shop.ownerPhone()
        check(b, recent.id, onOpen.id)
        assertEquals(listOf(open.id), b.store.list(Tables.document).map { it.id })
        a.store.saveKeepRules(shop.company, KeepRules(years = 0)); a.sync(shop.company)
        check(a, recent.id, onOpen.id)
        // Finished: it goes too, and the totals still hold.
        b.store.save(b.store.get(Tables.document, open.id)!!.apply { status = "invoiced" }); b.sync(shop.company)
        check(b, recent.id)
        a.sync(shop.company)
        check(a, recent.id)
        // Reopened: it and everything on it comes back, although none of that changed.
        val c = shop.ownerPhone()
        c.store.saveKeepRules(shop.company, KeepRules(years = null)); c.sync(shop.company)
        check(c, ancient.id, recent.id, onOpen.id)
        c.store.save(c.store.get(Tables.document, open.id)!!.apply { status = "open" }); c.sync(shop.company); a.sync(shop.company)
        check(a, recent.id, onOpen.id)
        assertEquals(1, a.documents.lines(open.id).size)
        // Unsent work is never thinned out.
        val late = spend("${year - 4}-01-01", 1)
        a.store.saveKeepRules(shop.company, KeepRules(years = 1))
        assertEquals(late.id, a.store.get(Tables.txn, late.id)!!.id)
    }

}
