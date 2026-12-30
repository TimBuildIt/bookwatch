package com.bookwatch.shared

import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.domain.closeYear
import com.bookwatch.shared.domain.yearsToClose
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.LineKind
import com.bookwatch.shared.schema.TaxRate
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaxAndYearsTest {
    private val w = World()

    private fun tax(name: String, percent: Long, fill: TaxRate.() -> Unit = {}) =
        Tables.taxRate.new(w.company) { this.name = name; this.percent = percent; fill() }.also { w.store.save(it) }

    @Test
    fun eachStatesRulesDecideWhatIsTaxed(): Unit = with(w) {
        val materialsOnly = tax("Here", 6000)
        val everything = tax("There", 7000) { taxLabor = true; taxPurchases = true; taxMileage = true }
        store.save(store.get(Tables.company, company)!!.apply { taxRateId = materialsOnly.id; rateId = rate(5000).id })
        val away = Tables.party.new(company) { name = "Away"; isCustomer = true; taxRateId = everything.id }.also { store.save(it) }
        val free = Tables.party.new(company) { name = "Church"; isCustomer = true; taxRateId = everything.id; taxExempt = true }.also { store.save(it) }

        fun invoice(party: String): Pair<Long, List<Boolean>> {
            val order = documents.new(company, DocType.WORK_ORDER) { partyId = party }
            documents.save(order, listOf(line("Pipe", 1000, 1_000_000).also { documents.retax(order, listOf(it), order.taxRateId) }))
            worked(order.id, 14, 8, 10, party)
            books.save(Tables.txn.new(company) { date = "2026-12-14"; amountCents = 3000; accountId = bank; workOrderId = order.id; billable = true; memo = "Dump" }, emptyList())
            val draft = billing.draft(company, null, listOf(order), null, LaborLines.PerDay, 0, periods)
            billing.commit(draft, draft.document, draft.lines, closeOrders = true)
            return store.get(Tables.document, draft.document.id)!!.taxCents to draft.lines.map { it.taxable }
        }
        // Labor 100.00, pipe 100.00, dump fee 30.00.
        assertEquals(600L to listOf(false, true, false), invoice(customer.id))
        assertEquals(1610L to listOf(true, true, true), invoice(away.id))
        assertEquals(0L to listOf(false, false, false), invoice(free.id))
    }

    @Test
    fun anItemThatIsNeverTaxedStaysUntaxed(): Unit = with(w) {
        val t = tax("Here", 6000)
        val food = Tables.item.new(company) { name = "Seed"; taxable = false }.also { store.save(it) }
        val lines = listOf(line("Seed", 1000, 10_000) { kind = LineKind.ITEM; itemId = food.id }, line("Install", 1000, 10_000) { kind = LineKind.LABOR }, line("Pipe", 1000, 10_000))
        val quote = documents.new(company, DocType.QUOTE)
        documents.retax(quote, lines, t.id)
        assertEquals(listOf(false, false, true), lines.map { it.taxable })
        documents.retax(quote, lines, null)
        assertEquals(listOf(false, false, false), lines.map { it.taxable })
    }

    @Test
    fun aNewPercentageLeavesOldInvoicesAlone(): Unit = with(w) {
        val t = tax("Here", 6000)
        val invoice = documents.new(company, DocType.INVOICE) { partyId = customer.id }
        documents.retax(invoice, emptyList(), t.id)
        documents.save(invoice, listOf(line("Pipe", 1000, 1_000_000, tax = true)))
        store.save(t.apply { percent = 8000 })
        val again = store.get(Tables.document, invoice.id)!!.apply { notes = "called" }
        documents.checkTax(again); documents.save(again, documents.lines(again.id))
        assertEquals(600, store.get(Tables.document, invoice.id)!!.taxCents)
        documents.setTax(again, t.id)
        assertEquals(8000, again.taxPercent)
    }

    @Test
    fun aClosedYearCantBeChangedUntilItIsUnlocked(): Unit = with(w) {
        today = "2027-01-10"
        val order = documents.new(company, DocType.WORK_ORDER) { partyId = customer.id; date = "2026-12-20" }
        documents.save(order, listOf(line("Pipe", 1000, 1_000_000)))
        val hours = worked(order.id, 14, 8, 10)
        val gas = Tables.txn.new(company) { date = "2026-12-14"; amountCents = 3000; accountId = bank }.also { books.save(it, emptyList()) }
        val invoice = documents.new(company, DocType.INVOICE) { partyId = customer.id; date = "2026-12-20" }
        documents.save(invoice, listOf(line("Old work", 1000, 500_000)))
        val draft = documents.new(company, DocType.INVOICE) { partyId = customer.id; date = "2026-12-21" }
        documents.save(draft, listOf(line("Unsent", 1000, 500_000)))
        store.save(store.get(Tables.document, invoice.id)!!.apply { status = "sent" })

        assertFailsWith<BookException> { store.closeYear(company, 2027, true, today) }
        store.closeYear(company, 2026, true, today)

        assertFailsWith<BookException> { books.save(gas.apply { amountCents = 1 }, emptyList()) }
        assertFailsWith<BookException> { books.delete(store.get(Tables.txn, gas.id)!!) }
        // Moving something out of the year or into it is a change to that year as well.
        assertFailsWith<BookException> { store.save(store.get(Tables.txn, gas.id)!!.apply { date = "2027-01-02" }) }
        assertFailsWith<BookException> { books.save(Tables.txn.new(company) { date = "2026-12-31"; amountCents = 5; accountId = bank }, emptyList()) }
        assertFailsWith<BookException> { documents.save(store.get(Tables.document, invoice.id)!!, listOf(line("Other", 1000, 1))) }
        assertFailsWith<BookException> { documents.delete(store.get(Tables.document, invoice.id)!!) }
        assertFailsWith<BookException> { store.save(store.get(Tables.document, draft.id)!!.apply { status = "sent" }) }
        assertFailsWith<BookException> { time.save(store.get(Tables.timeEntry, hours.id)!!.apply { note = "x" }) }
        // A refusal halfway leaves nothing behind.
        assertEquals("Old work", documents.lines(invoice.id).single().description)
        assertEquals(3000, store.get(Tables.txn, gas.id)!!.amountCents)

        // What belongs to the new year still works: invoicing last year's work, getting paid, checking the bank statement.
        val late = billing.draft(company, null, listOf(store.get(Tables.document, order.id)!!), null, LaborLines.PerDay, 0, periods)
        billing.commit(late, late.document, late.lines, closeOrders = true)
        assertEquals(late.document.id, store.get(Tables.timeEntry, hours.id)!!.invoiceId)
        documents.savePayment(invoice, documents.newPayment(invoice))
        assertEquals("paid", store.get(Tables.document, invoice.id)!!.status)
        store.save(store.get(Tables.txn, gas.id)!!.apply { cleared = true })

        store.closeYear(company, 2026, false, today)
        store.save(store.get(Tables.txn, gas.id)!!.apply { amountCents = 3500 })
        assertEquals(3500, store.get(Tables.txn, gas.id)!!.amountCents)
    }

    @Test
    fun onlyFinishedYearsWithSomethingInThemCanBeClosed(): Unit = with(w) {
        fun years() = store.yearsToClose(company, "2027-01-10", kotlinx.datetime.TimeZone.UTC)
        assertEquals(emptyList(), years())
        // A quote doesn't belong to a year, this year isn't over, and what was deleted doesn't count.
        documents.save(documents.new(company, DocType.QUOTE) { partyId = customer.id; date = "2021-05-01" }, listOf(line("Pipe", 1000, 1)))
        books.save(Tables.txn.new(company) { date = "2027-01-02"; amountCents = 5; accountId = bank }, emptyList())
        val gone = Tables.txn.new(company) { date = "2020-01-02"; amountCents = 5; accountId = bank }.also { books.save(it, emptyList()) }
        books.delete(store.get(Tables.txn, gone.id)!!)
        assertEquals(emptyList(), years())
        books.save(Tables.txn.new(company) { date = "2024-03-02"; amountCents = 5; accountId = bank }, emptyList())
        documents.save(documents.new(company, DocType.INVOICE) { partyId = customer.id; date = "2025-05-01" }, listOf(line("Pipe", 1000, 1)))
        worked(null, 14, 8, 10)
        assertEquals(listOf(2026, 2025, 2024), years())
        // A closed year stays in the list, or nobody could unlock it.
        store.closeYear(company, 2019, true, "2027-01-10")
        assertEquals(listOf(2026, 2025, 2024, 2019), years())
    }

    /** The server would refuse what was changed before the year was closed but sent after it. */
    @Test
    fun aYearClosesOnlyWhenEverythingIsSent(): Unit = with(w) {
        store.saveLink(store.link(company)!!.copy(connectionId = "server"))
        assertTrue(store.dirtyCount(company) > 0)
        assertFailsWith<BookException> { store.closeYear(company, 2025, true, today) }
        Tables.all.forEach { store.exec("UPDATE \"${it.name}\" SET _dirty = ''") }
        store.closeYear(company, 2025, true, today)
        assertEquals("2025", store.get(Tables.company, company)!!.closedYears)
        assertNull(store.list(Tables.txn).firstOrNull())
    }
}
