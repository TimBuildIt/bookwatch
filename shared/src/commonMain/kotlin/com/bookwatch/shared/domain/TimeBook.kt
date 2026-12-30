package com.bookwatch.shared.domain

import com.bookwatch.shared.pay.BillingStatus
import com.bookwatch.shared.pay.Timesheet
import com.bookwatch.shared.pay.Worked
import com.bookwatch.shared.pay.worked
import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Task
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.TimePause
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.time.Periods
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/** A problem to show to the person, in words they can act on. */
class BookException(message: String) : Exception(message)

/** Punching in and out, breaks, and editing time. */
class TimeBook(private val store: Store, private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {

    /** My running entry, whichever company it is for. There is never more than one. */
    fun running(): TimeEntry? {
        val me = store.links().mapNotNull { it.memberId }
        if (me.isEmpty()) return null
        return store.list(Tables.timeEntry, "end_at IS NULL AND member_id IN (${me.joinToString { "?" }})", me, "start_at DESC").firstOrNull()
    }

    fun pauses(entryId: String): List<TimePause> = store.list(Tables.timePause, "entry_id = ?", listOf(entryId), "start_at")

    /** The rate that applies: the task's, then the work order's, the customer's and the company's. */
    fun rateFor(companyId: String, partyId: String?, workOrder: Document?, task: Task? = null): String? =
        task?.rateId ?: workOrder?.rateId ?: store.get(Tables.party, partyId)?.rateId ?: store.get(Tables.company, companyId)?.rateId

    /** Puts [entry] on a work order and one of its tasks, taking over its customer and project and copying its rate. */
    fun assign(entry: TimeEntry, partyId: String?, workOrderId: String?, projectId: String? = null, rateId: String? = null, taskId: String? = entry.taskId) {
        val order = store.get(Tables.document, workOrderId)
        val task = store.get(Tables.task, taskId)?.takeIf { it.documentId == order?.id && it.deletedAt == null }
        entry.workOrderId = order?.id
        entry.taskId = task?.id
        entry.partyId = order?.partyId ?: partyId
        entry.projectId = order?.projectId ?: projectId
        setRate(entry, rateId ?: rateFor(entry.companyId, entry.partyId, order, task))
        if (entry.mileagePrice == 0L) {
            val company = store.get(Tables.company, entry.companyId)
            val usual = Units.of(company).distance
            if (entry.mileageTenths == 0L) entry.mileageUnit = usual
            entry.mileagePrice = Units.price(company?.mileagePrice ?: 0, usual, entry.mileageUnit)
        }
    }

    fun setRate(entry: TimeEntry, rateId: String?) {
        val rate = store.get(Tables.rate, rateId)
        entry.rateId = rate?.id
        entry.rateCents = rate?.hourlyCents
        entry.overtimeDailyMinutes = rate?.overtimeDailyMinutes
        entry.overtimeWeeklyMinutes = rate?.overtimeWeeklyMinutes
        entry.overtimePercent = rate?.overtimePercent
    }

    fun punchIn(companyId: String, workOrderId: String?, taskId: String? = null, at: Long = now()): TimeEntry = store.tx {
        if (running() != null) throw BookException("The timer is already running. Punch out first.")
        if (at > now()) throw BookException("The start can't be in the future.")
        val me = store.links().firstOrNull { it.companyId == companyId }?.memberId ?: throw BookException("You aren't set up in this company yet.")
        Tables.timeEntry.new(companyId) {
            memberId = me
            startAt = at
            assign(this, null, workOrderId, taskId = taskId)
        }.also { e ->
            problem(e)?.let { throw BookException(it) }
            store.save(e)
            val order = store.get(Tables.document, e.workOrderId)
            // Work has started, if this person may say so.
            if (order?.status == "open" && store.link(companyId)?.accessRules()?.edit(com.bookwatch.shared.access.Area.Work) == true) {
                order.status = "in_progress"
                store.save(order)
            }
        }
    }

    /** Stops the timer. Punching out during a break ends the entry where the break began. */
    fun punchOut(at: Long = now()): TimeEntry = store.tx {
        val e = running() ?: throw BookException("The timer isn't running.")
        val open = pauses(e.id).firstOrNull { it.endAt == null }
        val end = if (open != null) minOf(at, open.startAt) else at
        if (end < e.startAt) throw BookException("The end can't be before the start.")
        if (open != null) store.delete(open)
        e.endAt = end
        save(e)
        e
    }

    fun pauseOrResume(): Unit = store.tx {
        val e = running() ?: throw BookException("The timer isn't running.")
        val open = pauses(e.id).firstOrNull { it.endAt == null }
        if (open != null) { open.endAt = maxOf(now(), open.startAt); store.save(open) }
        else store.save(Tables.timePause.new(e.companyId) { entryId = e.id; startAt = now() })
    }

    /** What is wrong with [e], or null when it can be saved. */
    fun problem(e: TimeEntry): String? {
        val end = e.endAt
        val saved = store.get(Tables.timeEntry, e.id)
        return when {
            saved?.invoiceId != null && saved.deletedAt == null -> "This time is on an invoice. Change it there, or delete the invoice first."
            // Time from before this rule, from an import or kept for another company stays as it is.
            e.workOrderId == null && e.mirrorOf == null && e.importKey == null && (saved == null || saved.workOrderId != null) -> "Pick a work order. Time always goes on one."
            end == null && e.startAt > now() -> "A running timer can't start in the future."
            end != null && end < e.startAt -> "The end is before the start."
            end != null && e.breakMinutes * 60_000 > end - e.startAt -> "The break is longer than the time worked."
            else -> null
        }
    }

    /** Other entries of the same person at the same time: worth a warning, not a refusal. */
    fun overlaps(e: TimeEntry): Boolean = store.list(
        Tables.timeEntry, "company_id = ? AND member_id = ? AND id != ? AND start_at < ? AND (end_at IS NULL OR end_at > ?)",
        listOf(e.companyId, e.memberId ?: "", e.id, e.endAt ?: now(), e.startAt),
    ).isNotEmpty()

    fun save(e: TimeEntry) = store.tx {
        problem(e)?.let { throw BookException(it) }
        store.save(e)
        mirror(e)
    }

    fun delete(e: TimeEntry) = store.tx {
        if (store.get(Tables.timeEntry, e.id)?.invoiceId != null) throw BookException("This time is on an invoice. Delete the invoice first.")
        pauses(e.id).forEach { store.delete(it) }
        store.delete(e)
        store.get(Tables.timeEntry, mirrorId(e.id))?.takeIf { it.invoiceId == null && it.deletedAt == null }?.let { store.delete(it) }
    }

    /**
     * Keeps a copy of time worked for someone else in my own company, as time for them as a customer. The copy's id
     * follows from the original's, so however often and wherever this runs there is only ever one.
     */
    private fun mirror(e: TimeEntry) {
        val end = e.endAt ?: return
        val link = store.link(e.companyId) ?: return
        val target = link.mirrorTo?.takeIf { it != e.companyId } ?: return
        if (e.memberId == null || e.memberId != link.memberId) return
        val home = store.link(target) ?: return
        val from = store.get(Tables.company, e.companyId)?.name.orEmpty()
        val existing = store.get(Tables.timeEntry, mirrorId(e.id))
        if (existing?.invoiceId != null) return
        val customer = store.of(Tables.party, listOf(target), "name = ?", listOf(from)).firstOrNull()
            ?: Tables.party.new(target) { name = from; isCustomer = true }.also { store.save(it) }
        val breaks = pauses(e.id).sumOf { ((it.endAt ?: end) - it.startAt).coerceAtLeast(0) } / 60_000 + e.breakMinutes
        val copy = existing ?: Tables.timeEntry.new(target, mirrorId(e.id)) { memberId = home.memberId }
        copy.values["deleted_at"] = null
        copy.startAt = e.startAt
        copy.endAt = end
        copy.breakMinutes = breaks
        copy.mileageTenths = e.mileageTenths
        copy.mileagePrice = Units.price(copy.mileagePrice, copy.mileageUnit, e.mileageUnit)
        copy.mileageUnit = e.mileageUnit
        copy.mirrorOf = e.id
        copy.mirrorCompany = from
        copy.note = listOfNotNull(listOfNotNull(store.get(Tables.document, e.workOrderId)?.title, store.get(Tables.task, e.taskId)?.name).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { null }, e.note.takeIf { it.isNotBlank() }).joinToString(": ")
        if (existing == null) assign(copy, customer.id, null)
        store.save(copy)
    }

    // ---- Adding up

    /** Leaves out copies whose original is also being shown, so combined views don't count hours twice. */
    fun entries(companies: List<String>, where: String = "1=1", args: List<Any?> = emptyList()): List<TimeEntry> {
        val names = if (companies.size > 1) store.of(Tables.company, companies).map(Company::name).toSet() else emptySet()
        return store.of(Tables.timeEntry, companies, where, args, "start_at DESC").filter { it.mirrorOf == null || it.mirrorCompany !in names }
    }

    fun worked(rows: List<TimeEntry>): List<Worked> {
        if (rows.isEmpty()) return emptyList()
        val companies = rows.map { it.companyId }.distinct()
        val pauses = store.of(Tables.timePause, companies).groupBy { it.entryId }
        val status = store.of(Tables.document, companies, "type = 'invoice'").associate { it.id to it.status }
        return rows.map { e ->
            e.worked(
                pauses[e.id].orEmpty(),
                when {
                    e.invoiceId == null -> BillingStatus.Unbilled
                    status[e.invoiceId!!] == "paid" -> BillingStatus.Paid
                    else -> BillingStatus.Invoiced
                },
            )
        }
    }

    /** Time and money for the days from [from] up to [toExclusive]; loads the whole first week so overtime is right. */
    fun timesheet(companies: List<String>, from: LocalDate, toExclusive: LocalDate, periods: Periods): Timesheet {
        val start = periods.startOf(periods.weekStart(from).minus(1, DateTimeUnit.DAY)).toEpochMilliseconds()
        val end = periods.startOf(toExclusive).toEpochMilliseconds()
        val rows = entries(companies, "start_at < ? AND (end_at IS NULL OR end_at > ?)", listOf(end, start))
        return Timesheet(worked(rows), periods, Instant.fromEpochMilliseconds(now()))
    }

    companion object {
        /** The same id every time: the original's, marked as version 8 ("custom"). */
        fun mirrorId(id: String) = id.replaceRange(14, 15, "8")
    }
}
