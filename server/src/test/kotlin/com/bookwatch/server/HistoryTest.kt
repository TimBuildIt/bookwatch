package com.bookwatch.server

import com.bookwatch.shared.access.Role
import com.bookwatch.shared.domain.closeYear
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.sync.History
import com.bookwatch.shared.sync.HistoryRequest
import com.bookwatch.shared.sync.HistoryResponse
import com.bookwatch.shared.sync.ServerException
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HistoryTest : Bench() {
    @Test
    fun whoChangedWhatAndWhatItWasBefore() {
        val shop = Shop()
        val a = shop.owner
        val (office, _) = shop.hire("Ola", Role.Office.access)
        val acme = Tables.party.new(shop.company) { name = "Acme"; isCustomer = true; phone = "111" }
        a.store.save(acme); a.sync(shop.company); office.sync(shop.company)
        office.store.save(office.store.get(Tables.party, acme.id)!!.apply { phone = "222" })
        val invoice = office.documents.new(shop.company, DocType.INVOICE) { partyId = acme.id; title = "Roof" }
        office.documents.save(invoice, listOf(Tables.line.new(shop.company) { description = "Shingles"; unitPrice = 1_000_000; amountCents = 10_000 }))
        office.sync(shop.company)
        a.sync(shop.company)
        a.store.delete(a.store.get(Tables.party, acme.id)!!); a.sync(shop.company)

        val all = runBlocking { a.sync.history(shop.company, 0)!! }
        val told = History.tell(all, "$", TimeZone.UTC)
        val customer = told.filter { it.table == "party" }
        assertEquals(listOf("Olive deleted", "Ola changed", "Olive added"), customer.map { "${it.who} ${it.action}" })
        assertEquals(listOf("Phone: “111” → “222”"), customer[1].lines)
        val made = told.single { it.kind == "Invoice" && it.action == "added" }
        assertEquals("Ola" to "INV-0001 Roof", made.who to made.title)
        assertTrue("Customer or supplier: Acme" in made.lines && "Total: $100.00" in made.lines, "${made.lines}")
        assertEquals("INV-0001 Roof: Shingles", told.first { it.kind == "Line" }.title)

        // In pages it is the same list.
        val api = a.api(shop.session)
        val paged = ArrayList<Long>(); var before = 0L
        do {
            val r = runBlocking { api.post("/companies/${shop.company}/history", HistoryRequest.serializer(), HistoryRequest(before, 3), HistoryResponse.serializer()) }
            paged += r.entries.map { it.version }; before = r.next
        } while (before != 0L)
        assertEquals(all.entries.map { it.version }, paged)

        assertEquals(403, assertFailsWith<ServerException> { runBlocking { office.sync.history(shop.company, 0) } }.status)
    }

    @Test
    fun aCompanyManagerWithoutMoneyDoesntReadAboutMoneyHere() {
        val shop = Shop()
        val a = shop.owner
        val (manager, _) = shop.hire("Mia", "admin=view,time=edit")
        a.store.save(Tables.txn.new(shop.company) { date = todayIso(); amountCents = 12_345; memo = "Secret" }, Tables.party.new(shop.company) { name = "Acme"; phone = "555-1234" })
        a.sync(shop.company)
        val got = runBlocking { manager.sync.history(shop.company, 0)!! }
        assertTrue(got.entries.any { it.table == "party" })
        assertTrue(got.entries.none { it.table == "txn" || it.table == "money_account" })
        assertTrue("555-1234" !in "$got" && "Secret" !in "$got")
    }

    @Test
    fun theServerRefusesChangesToAClosedYear() {
        val shop = Shop()
        val a = shop.owner
        val b = shop.ownerPhone()
        val gas = Tables.txn.new(shop.company) { date = "${year - 1}-06-01"; amountCents = 3000 }
        a.store.save(gas); a.sync(shop.company); b.sync(shop.company)
        a.store.closeYear(shop.company, year - 1, true, todayIso()); a.sync(shop.company)
        // This phone hasn't heard of it yet.
        b.store.save(b.store.get(Tables.txn, gas.id)!!.apply { amountCents = 1 }, Tables.txn.new(shop.company) { date = todayIso(); amountCents = 700 })
        b.sync(shop.company)
        val why = b.store.refused(shop.company).single().second
        assertTrue("${year - 1} is closed for Shop" in why, why)
        a.sync(shop.company)
        assertEquals(setOf(3000L, 700L), a.store.list(Tables.txn).map { it.amountCents }.toSet())

        // Unlocked, the change that was kept on the phone goes through.
        a.store.closeYear(shop.company, year - 1, false, todayIso()); a.sync(shop.company)
        b.store.retryRefused(shop.company); b.sync(shop.company)
        a.sync(shop.company)
        assertEquals(1, a.store.get(Tables.txn, gas.id)!!.amountCents)
        assertEquals(0, b.store.dirtyCount(shop.company))
    }
}
