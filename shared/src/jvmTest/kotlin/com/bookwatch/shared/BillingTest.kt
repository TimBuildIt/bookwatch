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
    fun aWorkOrderPrintsEverythingItCharges(): Unit = with(w) {
        store.save(store.get(Tables.company, company)!!.apply { rateId = rate(7500).id; defaultMarkupPercent = 10_000 })
        val order = order("Shed")
        documents.save(order, listOf(line("Lumber", 10_000, 125_000) { note = "Pressure treated" }))
        worked(order.id, 14, 8, 10)
        fun bought(text: String, charged: Boolean) = books.save(Tables.txn.new(company) { date = "2026-12-14"; amountCents = 4000; accountId = bank; workOrderId = order.id; billable = charged; memo = text }, emptyList())
        bought("Dump fee", true); bought("Our lunch", false)
        val before = billing.printed(order, periods).map { it.description to it.amountCents }
        assertEquals(listOf("Lumber" to 12500L, "Labor" to 15000L, "Dump fee" to 4400L), before)
        // It still says the same once it is on an invoice, with the markup it was charged with.
        val draft = billing.draft(company, null, listOf(order), null, LaborLines.PerDay, 20_000, periods)
        assertEquals("Pressure treated", draft.lines.single { it.description == "Lumber" }.note)
        billing.commit(draft, draft.document, draft.lines, closeOrders = true)
        assertEquals(before.dropLast(1) + ("Dump fee" to 4800L), billing.printed(order, periods).map { it.description to it.amountCents })
    }

    @Test
    fun unitsOnOfferFollowTheCompanyAndWhatWasUsed(): Unit = with(w) {
        documents.save(order("Shed"), listOf(line("Wire", 1000, 1) { unit = "roll" }, line("Nails", 1000, 1) { unit = "EA" }))
        val offered = com.bookwatch.shared.domain.Units.offered(store, company)
        assertEquals("ea", offered.first()); assertTrue("ft" in offered && "roll" in offered && "EA" !in offered)
        books.setUnits(company, com.bookwatch.shared.domain.Units.Metric)
        assertTrue(com.bookwatch.shared.domain.Units.offered(store, company).let { "m" in it && "roll" in it && "ft" !in it })
    }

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
    fun cashCountsPaymentsAndAccrualCountsInvoices(): Unit = with(w) {
        val tax = Tables.taxRate.new(company) { name = "State"; percent = 10_000 }.also { store.save(it) }
        val tools = Tables.category.new(company) { name = "Tools" }
        val wood = Tables.category.new(company) { name = "Wood" }
        store.save(tools, wood)
        fun doc(type: String, on: String, vararg lines: com.bookwatch.shared.schema.Line) = documents.new(company, type) { partyId = customer.id; date = on; status = if (type == DocType.BILL) "open" else "sent" }
            .also { if (type == DocType.INVOICE) documents.setTax(it, tax.id); documents.save(it, lines.toList()) }
        fun pay(d: com.bookwatch.shared.schema.Document, on: String, cents: Long) = documents.savePayment(d, documents.newPayment(d).apply { date = on; amountCents = cents })
        // Invoiced in December for 1,000 and 100 tax, half of it paid in January.
        val job = doc(DocType.INVOICE, "2026-12-10", line("Deck", 1000, 10_000_000, tax = true))
        pay(job, "2027-01-05", 55_000)
        val bill = doc(DocType.BILL, "2026-12-11", line("Saw", 1000, 3_000_000) { categoryId = tools.id }, line("Boards", 1000, 1_000_000) { categoryId = wood.id })
        pay(bill, "2027-01-06", 40_000)
        // None of these is income or spending yet, whichever way it counts.
        documents.save(documents.new(company, DocType.INVOICE) { partyId = customer.id; date = "2026-12-12" }, listOf(line("Draft", 1000, 990_000)))
        store.save(doc(DocType.INVOICE, "2026-12-12", line("Void", 1000, 990_000)).apply { status = "cancelled" })
        // Bought at a counter: the same day both ways.
        books.save(Tables.txn.new(company) { date = "2026-12-20"; amountCents = 700; accountId = bank }, emptyList())

        fun sums(from: String, to: String) = reports.summary(listOf(company), from, to).let { listOf(it.income, it.spending, it.salesTax) }
        fun year2026() = sums("2026-01-01", "2027-01-01")
        fun year2027() = sums("2027-01-01", "2028-01-01")
        assertEquals(listOf(0L, 700L, 0L), year2026())
        assertEquals(listOf(50_000L, 40_000L, 5_000L), year2027())
        assertTrue("Cash accounting" in reports.basis(listOf(company)))

        val before = Tables.all.filter { it != Tables.company }.map { store.list(it) }
        store.save(store.get(Tables.company, company)!!.apply { accounting = "accrual" })
        assertEquals(listOf(100_000L, 40_700L, 10_000L), year2026())
        assertEquals(listOf(0L, 0L, 0L), year2027())
        val spent = reports.flows(listOf(company), "2026-01-01", "2027-01-01").first.filter { !it.income }.associate { it.category to it.cents }
        assertEquals(mapOf("Tools" to 30_000L, "Wood" to 10_000L, "No category" to 700L), spent)
        assertTrue("Accrual accounting" in reports.basis(listOf(company)))
        assertEquals(55_000, reports.open(listOf(company), DocType.INVOICE).sumOf { it.second })
        // Only the counting differs: no record was touched, and it can be switched back.
        assertEquals(before, Tables.all.filter { it != Tables.company }.map { store.list(it) })
        store.save(store.get(Tables.company, company)!!.apply { accounting = "cash" })
        assertEquals(listOf(50_000L, 40_000L, 5_000L), year2027())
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
