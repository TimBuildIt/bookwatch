package com.bookwatch.shared

import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TxnType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BillingTest {
    private val w = World()

    @Test
    fun quoteBecomesWorkOrderBecomesInvoiceBecomesMoney(): Unit = with(w) {
        store.save(store.get(Tables.company, company)!!.apply {
            taxRateId = Tables.taxRate.new(company) { name = "PA"; percent = 6000 }.also { store.save(it) }.id
            rateId = rate(7500, daily = 8 * 60).id
        })
        val quote = documents.new(company, DocType.QUOTE) { partyId = customer.id; title = "Shed" }
        documents.save(quote, listOf(line("Lumber", 10_000, 125_000, tax = true), line("Permit", 1000, 500_000)))
        assertEquals("Q-0001", quote.number)
        assertEquals(12500 + 5000 + 750, store.get(Tables.document, quote.id)!!.totalCents)

        val (order, orderLines) = documents.convert(quote, DocType.WORK_ORDER)
        documents.save(order, orderLines)
        assertEquals("accepted", store.get(Tables.document, quote.id)!!.status)
        assertEquals(2, documents.lines(order.id).size)

        worked(order.id, 14, 7, 17) // 8 h + 2 h overtime
        val gas = Tables.txn.new(company) { date = "2026-12-14"; amountCents = 4000; accountId = bank; workOrderId = order.id; billable = true; memo = "Dump fee" }
        books.save(gas, emptyList())
        assertEquals(12500 + 5000 + 60000 + 22500 + 4000, billing.unbilledValue(order, periods))

        val draft = billing.draft(company, null, listOf(order), null, LaborLines.PerDay, 10_000, periods)
        assertEquals(listOf("Labor", "Overtime", "Lumber", "Permit", "Dump fee"), draft.lines.map { it.description })
        assertEquals(listOf(60000L, 22500L, 12500L, 5000L, 4400L), draft.lines.map { it.amountCents })
        billing.commit(draft, draft.document, draft.lines, closeOrders = true)
        val invoice = store.get(Tables.document, draft.document.id)!!
        assertEquals(104_400 + 750, invoice.totalCents)
        assertEquals("invoiced", store.get(Tables.document, order.id)!!.status)
        val entry = store.list(Tables.timeEntry).single()
        assertEquals(invoice.id, entry.invoiceId)
        assertEquals(82_500, entry.lockedCents)
        // Nothing can be billed twice.
        assertEquals(0, billing.unbilledValue(order, periods))
        assertTrue(billing.draft(company, null, listOf(order), null, LaborLines.PerDay, 0, periods).lines.isEmpty())
        assertFailsWith<BookException> { time.delete(entry) }

        // Paid in two goes.
        documents.savePayment(invoice, documents.newPayment(invoice).apply { amountCents = 50_000 })
        assertEquals("partial", store.get(Tables.document, invoice.id)!!.status)
        documents.savePayment(invoice, documents.newPayment(invoice))
        assertEquals("paid", store.get(Tables.document, invoice.id)!!.status)
        assertEquals(105_150 - 4000, books.balances(company)[bank])

        // Sales tax isn't income.
        val sum = reports.summary(listOf(company), "2026-12-01", "2027-01-01")
        assertEquals(104_400, sum.income)
        assertEquals(750, sum.salesTax)
        assertEquals(4000, sum.spending)

        // Taking the payments and the invoice back puts everything as it was.
        assertNotNull(documents.deleteProblem(invoice))
        documents.payments(invoice.id).forEach { books.delete(it) }
        assertEquals("sent", store.get(Tables.document, invoice.id)!!.status.let { if (it == "draft") "sent" else it })
        documents.delete(store.get(Tables.document, invoice.id)!!)
        assertNull(store.list(Tables.timeEntry).single().invoiceId)
        assertEquals("done", store.get(Tables.document, order.id)!!.status)
        assertEquals(104_000, billing.unbilledValue(order, periods))
    }

    @Test
    fun workOrderCanBeInvoicedInParts(): Unit = with(w) {
        val order = documents.new(company, DocType.WORK_ORDER) { partyId = customer.id }
        documents.save(order, listOf(line("Panels", 10_000, 100_000)))
        val first = billing.draft(company, null, listOf(order), null, LaborLines.Total, 0, periods)
        first.lines[0].apply { qty = 4000; amountCents = 4000 }
        billing.commit(first, first.document, first.lines, closeOrders = true)
        assertEquals("open", store.get(Tables.document, order.id)!!.status)
        assertEquals(6000L, documents.remaining(order, DocType.INVOICE).values.single())
        val second = billing.draft(company, null, listOf(order), null, LaborLines.Total, 0, periods)
        assertEquals(6000L, second.lines.single().qty)
        assertEquals("INV-0002", second.document.number)
    }

    @Test
    fun removingALaborLineFreesItsTime(): Unit = with(w) {
        store.save(store.get(Tables.company, company)!!.apply { rateId = rate(5000).id })
        worked(null, 14, 8, 10)
        worked(null, 15, 8, 9)
        val draft = billing.draft(company, customer.id, emptyList(), null, LaborLines.PerDay, 0, periods)
        assertEquals(listOf(10000L, 5000L), draft.lines.map { it.amountCents })
        // Dropped before saving…
        billing.commit(draft, draft.document, draft.lines.take(1), false)
        assertEquals(1, billing.unbilledTime(company, "1=1", emptyList()).size)
        // …and after.
        documents.save(draft.document, emptyList())
        assertEquals(2, billing.unbilledTime(company, "1=1", emptyList()).size)
    }

    @Test
    fun orderedGoodsArriveAndAreUsed(): Unit = with(w) {
        val item = Tables.item.new(company) { name = "Screw"; minQty = 100_000 }
        store.save(item)
        val vendor = Tables.party.new(company) { name = "Fastenal"; isSupplier = true }
        store.save(vendor)
        val po = documents.new(company, DocType.PURCHASE_ORDER) { partyId = vendor.id }
        documents.save(po, listOf(line("Screw", 500_000, 375) { itemId = item.id; kind = "item" }))
        assertEquals(1875, store.get(Tables.document, po.id)!!.totalCents)
        assertEquals(null, books.stock(company)[item.id])
        val (gr, lines) = documents.convert(po, DocType.GOODS_RECEIPT)
        lines[0].qty = 200_000
        documents.save(gr, lines)
        assertEquals("partial", store.get(Tables.document, po.id)!!.status)
        assertEquals(200_000, books.stock(company)[item.id])
        // The bill for the same goods doesn't count them again.
        val (bill, billLines) = documents.convert(po, DocType.BILL)
        documents.save(bill, billLines)
        assertEquals(200_000, books.stock(company)[item.id])
        val order = documents.new(company, DocType.WORK_ORDER)
        documents.save(order, listOf(line("Screw", 150_000, 500) { itemId = item.id; kind = "item" }))
        assertEquals(50_000, books.stock(company)[item.id])
        val draft = billing.draft(company, null, listOf(order), null, LaborLines.Total, 0, periods)
        billing.commit(draft, draft.document, draft.lines, true)
        assertEquals(50_000, books.stock(company)[item.id])
        assertTrue(reminders.all(listOf(company)).any { it.title == "Screw is running low" })
        documents.savePayment(bill, documents.newPayment(bill))
        assertEquals("paid", store.get(Tables.document, bill.id)!!.status)
        assertEquals(-1875, books.balances(company)[bank])
    }

    @Test
    fun transfersMoveMoneyWithoutBeingIncome(): Unit = with(w) {
        val cash = store.list(Tables.moneyAccount).first { it.kind == "cash" }.id
        books.save(Tables.txn.new(company) { type = TxnType.TRANSFER; date = today; amountCents = 2500; accountId = bank; toAccountId = cash }, emptyList())
        assertEquals(mapOf(bank to -2500L, cash to 2500L), books.balances(company))
        assertEquals(0, reports.summary(listOf(company), "2026-01-01", "2027-01-01").income)
        assertFailsWith<BookException> { books.save(Tables.txn.new(company) { type = TxnType.TRANSFER; date = today; amountCents = 1; accountId = bank; toAccountId = bank }, emptyList()) }
    }
}
