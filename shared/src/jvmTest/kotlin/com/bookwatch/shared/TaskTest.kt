package com.bookwatch.shared

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours

/** Work orders split into tasks. */
class TaskTest {
    @Test
    fun timeMaterialsAndPurchasesAreKeptApartByTask(): Unit = with(World()) {
        store.save(store.get(Tables.company, company)!!.apply { rateId = rate(5000).id })
        val job = order("Addition")
        val electrical = documents.addTask(job, "Electrical")
        val mechanical = documents.addTask(job, " Mechanical ")
        assertEquals(electrical.id, documents.addTask(job, "electrical").id)
        assertEquals(listOf("Electrical", "Mechanical"), documents.tasks(job.id).map { it.name })
        // One task can have its own rate.
        store.save(mechanical.apply { rateId = rate(8000).id })

        documents.save(job, listOf(line("Wire", 1000, 100_000) { taskId = electrical.id }, line("Permit", 1000, 200_000), line("Pipe", 1000, 300_000) { taskId = mechanical.id }))
        worked(job.id, 14, 8, 10, task = electrical.id)
        worked(job.id, 14, 10, 11, task = mechanical.id)
        worked(job.id, 14, 11, 12)
        books.save(Tables.txn.new(company) { date = "2026-12-14"; amountCents = 700; accountId = bank; workOrderId = job.id; taskId = electrical.id; billable = true; memo = "Breaker" }, emptyList())

        val sums = billing.tasks(job, periods)
        assertEquals(listOf("Electrical", "Mechanical", null), sums.map { it.task?.name })
        assertEquals(listOf(2.hours, 1.hours, 1.hours), sums.map { it.time })
        assertEquals(listOf(10_000L, 8_000L, 5_000L), sums.map { it.laborCents })
        assertEquals(listOf(1_000L, 3_000L, 2_000L), sums.map { it.materialCents })
        assertEquals(listOf(700L, 0L, 0L), sums.map { it.purchaseCents })
        // Together they are what the whole work order is worth.
        assertEquals(billing.unbilledValue(job, periods), sums.sumOf { it.totalCents })

        val draft = billing.draft(company, null, listOf(job), null, LaborLines.Total, 0, periods)
        assertEquals(listOf(null, null, "Electrical", "Electrical", "Electrical", "Mechanical", "Mechanical"), draft.lines.map { l -> store.get(Tables.task, l.taskId)?.name })
        assertEquals(29_700, draft.lines.sumOf { it.amountCents })
        billing.commit(draft, draft.document, draft.lines, closeOrders = true)
        assertEquals(listOf(electrical.id, mechanical.id), documents.lines(draft.document.id).mapNotNull { it.taskId }.distinct())
        assertEquals(0, billing.unbilledValue(job, periods))
    }

    @Test
    fun aDeletedTaskLeavesWhatWasUnderIt(): Unit = with(World()) {
        val job = order("Addition"); val task = documents.addTask(job, "Electrical")
        documents.save(job, listOf(line("Wire", 1000, 100_000) { taskId = task.id }))
        worked(job.id, 14, 8, 10, task = task.id)
        store.delete(task)
        val sum = billing.tasks(job, periods).single()
        assertNull(sum.task)
        assertEquals(2.hours to 1_000L, sum.time to sum.materialCents)
        // Saving the work order again forgets it, and time can't be put on it.
        documents.save(job, documents.lines(job.id))
        assertNull(documents.lines(job.id).single().taskId)
        assertNull(worked(job.id, 15, 8, 10, task = task.id).taskId)
    }

    @Test
    fun aTaskOnlyFitsItsOwnWorkOrder(): Unit = with(World()) {
        val a = order("A"); val b = order("B"); val task = documents.addTask(a, "Electrical")
        assertNull(worked(b.id, 14, 8, 10, task = task.id).taskId)
        // A line that is pasted into another work order gets a task of the same name there.
        documents.save(b, listOf(line("Wire", 1000, 100_000) { taskId = task.id }))
        val copy = documents.tasks(b.id).single()
        assertEquals("Electrical" to copy.id, copy.name to documents.lines(b.id).single().taskId)
        assertEquals(1, documents.tasks(a.id).size)
        // Moving time to another work order takes it off the task.
        val e = worked(a.id, 15, 8, 10, task = task.id)
        time.assign(e, null, b.id); time.save(e)
        assertNull(e.taskId)
        assertFailsWith<BookException> { documents.addTask(a, " ") }
    }

    @Test
    fun timeAlwaysGoesOnAWorkOrder(): Unit = with(World()) {
        val job = order("A")
        assertFailsWith<BookException> { time.punchIn(company, null) }
        val e = worked(job.id, 14, 8, 10)
        assertFailsWith<BookException> { time.save(e.apply { workOrderId = null }) }
        // Time from before this rule can still be corrected.
        val old = Tables.timeEntry.new(company) { memberId = me; startAt = at(13, 8); endAt = at(13, 9); partyId = customer.id }.also { store.save(it) }
        time.save(old.apply { note = "Corrected" })
        assertEquals("Corrected", store.get(Tables.timeEntry, old.id)!!.note)
        // And a work order with time on it stays, or that time would have none.
        assertFailsWith<IllegalStateException> { documents.delete(job) }
        time.delete(store.get(Tables.timeEntry, e.id)!!)
        documents.addTask(job, "Electrical")
        documents.delete(job)
        assertEquals(0, store.list(Tables.task).size)
    }

    /** An older app skipped what it didn't know; after the update it has to ask for everything once more. */
    @Test
    fun aDatabaseThatGetsNewColumnsIsFetchedAgain() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val w = World(driver)
        w.store.saveLink(w.store.link(w.company)!!.copy(cursor = 40))
        assertEquals(40, Store(driver).link(w.company)!!.cursor)
        driver.execute(null, "DROP TABLE task", 0)
        val again = Store(driver)
        assertEquals(0, again.link(w.company)!!.cursor)
        assertEquals("Mine", again.get(Tables.company, w.company)!!.name)
        assertEquals(0, again.list(Tables.document, "type = ?", listOf(DocType.WORK_ORDER)).size)
    }
}
