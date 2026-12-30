package com.bookwatch.shared

import com.bookwatch.shared.domain.TimewatchImport
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.newId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class TimewatchTest {
    @Test
    fun everythingComesAlongOnceWithTheSameAmounts(): Unit = with(World()) {
        val (client, project, task, rate, invoice) = List(5) { newId() }
        val entries = List(4) { newId() }
        fun entry(i: Int, status: String, inv: String?, locked: Long?) = mapOf(
            "id" to entries[i], "client_id" to client, "project_id" to project, "task_id" to task, "rate_id" to rate, "hourly_rate_cents" to 5000L, "billing_status" to status, "invoice_id" to inv,
            "locked_amount_cents" to locked, "start_at" to at(1 + i, 8), "end_at" to at(1 + i, 10), "break_minutes" to 30L, "note" to "n", "mileage_tenths" to 100L, "mills_per_mile" to 700L,
        )
        val file = mapOf(
            "client" to listOf(mapOf("id" to client, "name" to "Acme", "phone" to "1")),
            "project" to listOf(mapOf("id" to project, "client_id" to client, "name" to "House")),
            "task" to listOf(mapOf("id" to task, "project_id" to project, "name" to "Framing")),
            "rate" to listOf(mapOf("id" to rate, "name" to "Std", "hourly_cents" to 5000L, "overtime_percent" to 150L)),
            "invoice" to listOf(mapOf("id" to invoice, "client_id" to client, "number" to "7", "issued_on" to "2026-12-05", "total_cents" to 10_100L, "status" to "invoiced", "tax_cents" to 100L, "adjust_cents" to -5L)),
            "invoice_item" to listOf(mapOf("id" to newId(), "invoice_id" to invoice, "description" to "Nails", "quantity_thousandths" to 3000L, "unit_cents" to 333L, "amount_cents" to 1000L)),
            "invoice_payment" to listOf(mapOf("id" to newId(), "invoice_id" to invoice, "paid_on" to "2026-12-10", "amount_cents" to 4000L)),
            "time_entry" to listOf(entry(0, "invoiced", invoice, null), entry(1, "paid", null, 7777), entry(2, "unbilled", null, null), entry(3, "unbilled", null, null) + ("deleted_at" to 1L)),
        )
        val import = TimewatchImport(store, company, tz) { file[it].orEmpty() }
        val r = import.run()
        assertEquals(listOf(1, 1, 3, 2), listOf(r.customers, r.orders, r.entries, r.invoices))
        val doc = store.get(Tables.document, invoice)!!
        assertEquals("partial", doc.status)
        assertEquals(10_100, documents.lines(invoice).sumOf { it.amountCents } + doc.taxCents)
        assertEquals(4000, documents.paidCents(doc))
        val paid = store.get(Tables.document, store.get(Tables.timeEntry, entries[1])!!.invoiceId)!!
        assertEquals("paid" to 7777L, paid.status to paid.totalCents)
        val open = store.get(Tables.timeEntry, entries[2])!!
        assertEquals(null, open.invoiceId)
        assertEquals("House", assertNotNull(store.get(Tables.document, open.workOrderId)).title)
        assertEquals("Framing", assertNotNull(store.get(Tables.task, open.taskId)).name)
        assertEquals(0, store.list(Tables.project).size)
        // 1.5 h at $50 and 10 miles at 70 cents.
        assertEquals(8200, billing.unbilledValue(store.get(Tables.document, project)!!, periods))
        // Old money doesn't change today's balances, and a second import adds nothing.
        assertEquals(0, books.balances(company).values.sum())
        import.run().let { assertEquals(0, it.customers + it.orders + it.entries + it.invoices) }
        assertEquals(1, store.list(Tables.task).size)
    }

    /** A company that got its projects as projects keeps getting them that way, or its time would be split over two work orders. */
    @Test
    fun anOlderImportGoesOnTheWayItStarted(): Unit = with(World()) {
        val (project, task, entry) = List(3) { newId() }
        store.save(Tables.project.new(company, project) { name = "House" })
        val file = mapOf(
            "project" to listOf(mapOf("id" to project, "name" to "House")), "task" to listOf(mapOf("id" to task, "project_id" to project, "name" to "Framing")),
            "time_entry" to listOf(mapOf("id" to entry, "project_id" to project, "task_id" to task, "start_at" to at(1, 8), "end_at" to at(1, 9), "billing_status" to "unbilled")),
        )
        TimewatchImport(store, company, tz) { file[it].orEmpty() }.run()
        assertEquals("Framing", store.get(Tables.document, store.get(Tables.timeEntry, entry)!!.workOrderId)!!.title)
        assertEquals(project, store.get(Tables.timeEntry, entry)!!.projectId)
        assertEquals(0, store.list(Tables.task).size)
    }
}
