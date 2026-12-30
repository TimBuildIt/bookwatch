package com.bookwatch.shared

import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.isCreditNote
import com.bookwatch.shared.domain.statusText
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TxnType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Customers who paid too much, credit notes and refunds. */
class CreditTest {
    /** [price] is in cents; with tax it is taxed at 10%. */
    private fun World.invoice(price: Long, tax: Boolean = false, party: String? = customer.id): Document {
        val rate = if (tax) Tables.taxRate.new(company) { name = "Tax"; percent = 10_000; taxMaterials = true }.also { store.save(it) } else null
        return documents.new(company, DocType.INVOICE) { partyId = party; status = "sent" }.also { documents.setTax(it, rate?.id); documents.save(it, listOf(line("Work", 1000, price * 100, tax))) }
    }
    private fun World.pay(d: Document, cents: Long, on: String = "2026-12-28") = documents.savePayment(d, documents.newPayment(d).apply { amountCents = cents; date = on })
    private fun World.now(d: Document) = store.get(Tables.document, d.id)!!
    private fun World.sums(from: String = "2026-01-01", to: String = "2027-01-01") = reports.summary(listOf(company), from, to).let { Triple(it.income, it.spending, it.salesTax) }

    @Test
    fun whatWasPaidTooMuchPaysTheNextInvoice(): Unit = with(World()) {
        val a = invoice(40_000); pay(a, 50_000)
        assertEquals("paid", now(a).status)
        assertEquals(listOf(a.id to 10_000L), documents.creditLeft(listOf(company)).map { it.first.id to it.second })
        val other = Tables.party.new(company) { name = "Someone else" }.also { store.save(it) }
        assertEquals(0, documents.creditFor(invoice(1_000, party = other.id)))

        val b = invoice(6_000)
        assertEquals(10_000, documents.creditFor(b))
        assertFailsWith<BookException> { documents.useCredit(b, 6_001) }
        documents.useCredit(b, 6_000)
        assertEquals("paid", now(b).status)
        val c = invoice(9_000)
        assertFailsWith<BookException> { documents.useCredit(c, 9_000) }
        // Nothing of a refused one stays behind.
        assertEquals(4_000, documents.creditFor(c))
        documents.useCredit(c, 4_000)
        assertEquals("partial", now(c).status)
        assertEquals(5_000, reports.open(listOf(company), DocType.INVOICE).single { it.first.id == c.id }.second)
        // The bank got 500 dollars once, whatever it was used for.
        assertEquals(50_000, books.balances(company)[bank])
        assertEquals(Triple(50_000L, 0L, 0L), sums())

        // Credit that was used keeps its invoices, and taking it off puts everything back.
        assertTrue(documents.deleteProblem(b)!!.contains("Credit was used"))
        documents.deleteCredit(documents.credits(b.id).single())
        assertEquals("sent", now(b).status)
        assertEquals(6_000, documents.creditFor(b))
    }

    @Test
    fun aCreditNoteCanBePaidOutOrUsed(): Unit = with(World()) {
        val a = invoice(10_000, tax = true); pay(a, 11_000)
        assertEquals(Triple(10_000L, 0L, 1_000L), sums())
        val (note, lines) = documents.creditNote(now(a))
        documents.checkTax(note); documents.save(note, lines)
        assertTrue(now(note).isCreditNote)
        assertEquals(-11_000 to "Credit left", now(note).totalCents.toInt() to now(note).statusText())
        // It isn't owed to us, and nobody is reminded to pay it.
        assertEquals(emptyList(), reports.open(listOf(company), DocType.INVOICE))
        assertTrue(documents.deleteProblem(now(a))!!.contains("credit note"))

        val refund = documents.refund(now(note))
        assertEquals(TxnType.EXPENSE to 11_000L, refund.type to refund.amountCents)
        documents.savePayment(now(note), refund.apply { amountCents = 5_500 })
        assertEquals("partial", now(note).status)
        val b = invoice(5_000, tax = true)
        documents.useCredit(b, 5_500)
        assertEquals("paid" to "Used", now(b).status to now(note).statusText())
        assertEquals(0, documents.creditLeft(listOf(company)).size)
        // 110 came in, 55 went back: what is left is the second invoice with its tax. A refund isn't spending.
        assertEquals(Triple(5_000L, 0L, 500L), sums())
        assertEquals(5_500, books.balances(company)[bank])
        store.save(store.get(Tables.company, company)!!.apply { accounting = "accrual" })
        assertEquals(Triple(5_000L, 0L, 500L), sums())
    }

    @Test
    fun salesTaxFollowsTheCredit(): Unit = with(World()) {
        val a = invoice(10_000, tax = true); pay(a, 16_500, "2026-11-10")
        // Only the tax of the invoice itself, the other 55 has none yet.
        assertEquals(Triple(15_500L, 0L, 1_000L), sums())
        val b = invoice(5_000, tax = true)
        documents.useCredit(b, 5_500)
        assertEquals(Triple(15_500L, 0L, 1_000L), sums(to = "2026-12-01"))
        assertEquals(Triple(15_000L, 0L, 1_500L), sums())
    }

    @Test
    fun aCancelledInvoiceLeavesItsPaymentAsCredit(): Unit = with(World()) {
        val a = invoice(10_000); pay(a, 4_000)
        documents.save(now(a).apply { status = "cancelled" }, documents.lines(a.id))
        assertEquals(4_000, documents.creditFor(invoice(9_000)))
    }

    @Test
    fun aCreditNotePutsThingsBackInStock(): Unit = with(World()) {
        val part = Tables.item.new(company) { name = "Filter"; sellPrice = 100_000 }.also { store.save(it) }
        val a = documents.new(company, DocType.INVOICE) { partyId = customer.id; status = "sent" }.also { documents.save(it, listOf(line("Filter", 3000, 100_000) { itemId = part.id })) }
        assertEquals(-3000, books.stock(company)[part.id])
        val (note, lines) = documents.creditNote(now(a))
        documents.save(note, lines.onEach { it.qty = -1000 })
        assertEquals(-2000, books.stock(company)[part.id])
    }
}
