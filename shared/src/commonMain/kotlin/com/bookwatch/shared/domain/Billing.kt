package com.bookwatch.shared.domain

import com.bookwatch.shared.money.centsToPrice
import com.bookwatch.shared.money.roundDiv
import com.bookwatch.shared.pay.Timesheet
import com.bookwatch.shared.pay.WorkPiece
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.LineKind
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Task
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.schema.TxnType
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.time.Periods
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.plus
import kotlin.time.Duration

/** How the hours are listed on an invoice. */
enum class LaborLines(val label: String) { PerDay("One line per day"), PerEntry("One line per entry"), Total("One line in total") }

/** An invoice being put together. [timeLines] says which entries each labor or mileage line stands for. */
class InvoiceDraft(val document: Document, val lines: List<Line>, val timeLines: Map<String, List<String>>, val orders: List<Document>)

/** What one task of a work order came to; no [task] for what isn't under one. Amounts are before tax. */
class TaskSum(val task: Task?, val time: Duration, val laborCents: Long, val materialCents: Long, val purchaseCents: Long) {
    val totalCents get() = laborCents + materialCents + purchaseCents
}

/** Turns work orders, their time and their purchases into one invoice. */
class Billing(private val store: Store, private val documents: Documents, private val time: TimeBook) {

    fun unbilledTime(company: String, where: String, args: List<Any?>): List<TimeEntry> = store.of(
        Tables.timeEntry, listOf(company), "invoice_id IS NULL AND billable = 1 AND end_at IS NOT NULL AND ($where)", args, "start_at",
    )

    /** Purchases to charge on that aren't on any invoice yet. */
    fun unbilledPurchases(company: String, orderIds: List<String>): List<Txn> = if (orderIds.isEmpty()) emptyList() else store.of(
        Tables.txn, listOf(company),
        "type = '${TxnType.EXPENSE}' AND billable = 1 AND work_order_id IN (${orderIds.joinToString { "?" }}) AND id NOT IN (SELECT source_txn_id FROM line WHERE source_txn_id IS NOT NULL AND deleted_at IS NULL)",
        orderIds, "date",
    )

    /** What is ready to be billed on each of a company's work orders, in cents before tax. */
    fun unbilledValue(order: Document, periods: Periods): Long {
        val left = documents.remaining(order, DocType.INVOICE)
        val materials = documents.lines(order.id).sumOf { l -> if (l.qty == 0L) 0L else roundDiv(l.amountCents * left.getValue(l.id), l.qty) }
        val hours = priced(order.companyId, unbilledTime(order.companyId, "work_order_id = ?", listOf(order.id)), periods).sumOf { it.amountCents ?: 0 }
        return materials + hours + unbilledPurchases(order.companyId, listOf(order.id)).sumOf { it.amountCents }
    }

    /** A work order split into its tasks, in their order, and what is under none of them last. */
    fun tasks(order: Document, periods: Periods): List<TaskSum> {
        val tasks = documents.tasks(order.id)
        val known = tasks.map { it.id }.toSet()
        fun <T> List<T>.under(of: (T) -> String?) = groupBy { of(it)?.takeIf { id -> id in known } }
        val time = store.of(Tables.timeEntry, listOf(order.companyId), "work_order_id = ?", listOf(order.id))
        val sheet = sheet(order.companyId, time, periods)
        val hours = time.under { it.taskId }
        val lines = documents.lines(order.id).under { it.taskId }
        val bought = store.of(Tables.txn, listOf(order.companyId), "work_order_id = ?", listOf(order.id)).under { it.taskId }
        return (tasks + null).filter { it != null || null in hours || null in lines || null in bought }.map { t ->
            TaskSum(
                t, hours[t?.id].orEmpty().fold(Duration.ZERO) { sum, e -> sum + sheet!!.entryWorked(e.id) }, hours[t?.id].orEmpty().sumOf { sheet!!.entryAmount(it.id) ?: 0 },
                lines[t?.id].orEmpty().sumOf { it.amountCents }, bought[t?.id].orEmpty().sumOf { if (it.type == TxnType.INCOME) -it.amountCents else it.amountCents },
            )
        }
    }

    /** How long each entry of a work order was worked and what it comes to; no amount without a rate. */
    fun worth(order: Document, periods: Periods): Map<String, Pair<Duration, Long?>> {
        val time = store.of(Tables.timeEntry, listOf(order.companyId), "work_order_id = ?", listOf(order.id))
        val sheet = sheet(order.companyId, time, periods) ?: return emptyMap()
        return time.associate { it.id to (sheet.entryWorked(it.id) to sheet.entryAmount(it.id)) }
    }

    /**
     * What a work order prints with prices: its lines, its time and the purchases charged on, whether they are on an
     * invoice already or not. What isn't charged to the customer stays off. Nothing of it is saved.
     */
    fun printed(order: Document, periods: Periods): List<Line> {
        val company = order.companyId
        val tax = store.get(Tables.taxRate, order.taxRateId)
        val tasks = documents.tasks(order.id).associateBy { it.id }
        val entries = store.of(Tables.timeEntry, listOf(company), "work_order_id = ? AND billable = 1 AND end_at IS NOT NULL", listOf(order.id), "start_at")
        val several = entries.map { it.memberId }.distinct().size > 1
        val time = entries.groupBy { tasks[it.taskId] }.flatMap { (task, list) -> labor(company, list, LaborLines.PerDay, several, task, periods).map { it.first } }.sortedBy { it.date.orEmpty() }
        val markup = store.get(Tables.company, company)?.defaultMarkupPercent ?: 0
        val bought = store.of(Tables.txn, listOf(company), "type = '${TxnType.EXPENSE}' AND billable = 1 AND work_order_id = ?", listOf(order.id), "date").map { t ->
            val billed = store.list(Tables.line, "source_txn_id = ?", listOf(t.id)).firstOrNull()
            Tables.line.new(company) {
                kind = LineKind.EXPENSE; taskId = t.taskId; date = t.date
                description = billed?.description ?: t.memo.ifBlank { store.get(Tables.party, t.partyId)?.name ?: "Purchase" }
                qty = billed?.qty ?: 1000
                unitPrice = billed?.unitPrice ?: centsToPrice(t.amountCents)
                markupPercent = billed?.markupPercent ?: markup
                recalculate()
            }
        }
        (time + bought).forEach { it.taxable = documents.taxed(tax, it) }
        return documents.lines(order.id) + time + bought
    }

    /** The timesheet around these entries. */
    private fun sheet(company: String, entries: List<TimeEntry>, periods: Periods): Timesheet? {
        if (entries.isEmpty()) return null
        val from = periods.dateOf(Instant.fromEpochMilliseconds(entries.minOf { it.startAt }))
        val now = Clock.System.now().toEpochMilliseconds()
        val to = periods.dateOf(Instant.fromEpochMilliseconds(entries.maxOf { it.endAt ?: maxOf(now, it.startAt) })).plus(1, DateTimeUnit.DAY)
        return time.timesheet(listOf(company), from, to, periods)
    }

    fun draft(
        company: String,
        partyId: String?,
        orders: List<Document>,
        entryIds: Set<String>?,
        style: LaborLines,
        purchaseMarkup: Long,
        periods: Periods,
    ): InvoiceDraft {
        val first = orders.firstOrNull()
        // The vehicle and purchase order go onto the invoice when all orders share them, and otherwise onto each order's lines.
        val about = orders.associate { it.id to About(it.assetId, it.meter, it.meterUnit, it.poNumber) }
        val shared = about.values.distinct().singleOrNull()
        val apart = if (shared == null) about else emptyMap()
        val doc = documents.new(company, DocType.INVOICE, usualTax = false) {
            this.partyId = first?.partyId ?: partyId
            projectId = orders.map { it.projectId }.distinct().singleOrNull()
            title = orders.joinToString(", ") { it.title.ifBlank { it.number } }
            siteAddress = first?.siteAddress.orEmpty()
            sourceId = orders.singleOrNull()?.id
            if (shared != null) { assetId = shared.assetId; meter = shared.meter; meterUnit = shared.meterUnit; poNumber = shared.poNumber }
            documents.setTax(this, first?.taxRateId ?: documents.usualTax(company, this.partyId))
        }
        val tax = store.get(Tables.taxRate, doc.taxRateId)
        val lines = ArrayList<Line>()
        val timeLines = LinkedHashMap<String, List<String>>()

        val entries = if (entryIds != null) unbilledTime(company, "1=1", emptyList()).filter { it.id in entryIds }
        else if (orders.isNotEmpty()) unbilledTime(company, "work_order_id IN (${orders.joinToString { "?" }})", orders.map { it.id })
        else unbilledTime(company, "party_id = ?", listOf(partyId ?: ""))
        val tasks = orders.flatMap { documents.tasks(it.id) }.associateBy { it.id }
        val several = entries.map { it.memberId }.distinct().size > 1
        entries.groupBy { apart[it.workOrderId] to tasks[it.taskId] }.flatMap { (what, list) -> labor(company, list, style, several, what.second, periods).onEach { (line, _) -> what.first?.into(line) } }.sortedBy { it.first.date.orEmpty() }.forEach { (line, ids) -> line.taxable = documents.taxed(tax, line); lines += line; timeLines[line.id] = ids }

        orders.forEach { order ->
            val left = documents.remaining(order, DocType.INVOICE)
            documents.lines(order.id).filter { left.getValue(it.id) > 0 }.forEach { l ->
                lines += Tables.line.new(company) {
                    val own = id
                    values.putAll(l.values)
                    id = own
                    sourceLineId = l.id
                    qty = left.getValue(l.id)
                    if (taskId !in tasks) taskId = null
                    // What was ticked on the order stays, unless the order had no tax picked.
                    if (order.taxRateId == null) taxable = documents.taxed(tax, this)
                    apart[order.id]?.into(this)
                    recalculate()
                }
            }
        }
        unbilledPurchases(company, orders.map { it.id }).forEach { t ->
            lines += Tables.line.new(company) {
                kind = LineKind.EXPENSE
                sourceTxnId = t.id
                taskId = t.taskId?.takeIf { it in tasks }
                date = t.date
                description = t.memo.ifBlank { store.get(Tables.party, t.partyId)?.name ?: "Purchase" }
                // Tax paid at the store is part of what it cost.
                unitPrice = centsToPrice(t.amountCents)
                unitCost = centsToPrice(t.amountCents)
                markupPercent = purchaseMarkup
                taxable = documents.taxed(tax, this)
                apart[t.workOrderId]?.into(this)
                recalculate()
            }
        }
        // Each task's hours, materials and purchases together, and what is under none first.
        val order = tasks.keys.toList()
        if (tasks.isNotEmpty()) lines.sortBy { order.indexOf(it.taskId) }
        lines.forEachIndexed { i, l -> l.documentId = doc.id; l.position = i.toLong() }
        return InvoiceDraft(doc, lines, timeLines, orders)
    }

    /**
     * Saves the invoice and ties its time and work orders to it. Lines the person removed from the draft leave their
     * time unbilled. Work orders with nothing left become "invoiced" when [closeOrders].
     */
    fun commit(draft: InvoiceDraft, doc: Document, lines: List<Line>, closeOrders: Boolean) = store.tx {
        documents.save(doc, lines)
        lines.forEach { line ->
            val ids = draft.timeLines[line.id] ?: return@forEach
            val entries = ids.mapNotNull { store.get(Tables.timeEntry, it) }
            // Another device may have invoiced it in the meantime.
            if (entries.any { it.invoiceId != null && it.invoiceId != doc.id }) throw BookException("Some of this time was invoiced in the meantime. Start the invoice again.")
            val seconds = entries.map { ((it.endAt ?: it.startAt) - it.startAt).coerceAtLeast(1) }
            val total = seconds.sum()
            var left = line.amountCents
            entries.forEachIndexed { i, e ->
                val share = if (i == entries.lastIndex) left else roundDiv(line.amountCents * (seconds[i] / 1000), (total / 1000).coerceAtLeast(1))
                left -= share
                e.lockedCents = (if (e.invoiceId == doc.id) e.lockedCents ?: 0 else 0) + share
                e.invoiceId = doc.id
                e.invoiceLineId = e.invoiceLineId ?: line.id
                store.save(e)
            }
        }
        if (closeOrders) draft.orders.forEach { o ->
            val fresh = store.get(Tables.document, o.id) ?: return@forEach
            val nothingLeft = documents.remaining(fresh, DocType.INVOICE).values.all { it <= 0 }
            if (nothingLeft && fresh.status != "cancelled") { fresh.status = "invoiced"; store.save(fresh) }
        }
    }

    /** What a work order is for. A line that already says so itself keeps that. */
    private data class About(val assetId: String?, val meter: Long?, val meterUnit: String, val poNumber: String) {
        fun into(l: Line) {
            if (l.assetId == null && assetId != null) { l.assetId = assetId; l.meter = meter; l.meterUnit = meterUnit }
            if (l.poNumber.isEmpty()) l.poNumber = poNumber
        }
    }

    private fun priced(company: String, entries: List<TimeEntry>, periods: Periods): List<WorkPiece> {
        val ids = entries.map { it.id }.toSet()
        return sheet(company, entries, periods)?.pieces.orEmpty().filter { it.entry.id in ids }
    }

    private fun labor(company: String, entries: List<TimeEntry>, style: LaborLines, several: Boolean, task: Task?, periods: Periods): List<Pair<Line, List<String>>> {
        val pieces = priced(company, entries, periods)
        val people = store.of(Tables.member, listOf(company)).associate { it.id to it.name }
        val out = ArrayList<Pair<Line, List<String>>>()
        val groups = pieces.groupBy { p ->
            val rate = Triple(p.entry.hourlyRateCents, p.entry.overtime?.percent, if (several) p.entry.memberId else null)
            when (style) {
                LaborLines.PerDay -> Triple(p.date.toString(), rate, "")
                LaborLines.PerEntry -> Triple(p.date.toString(), rate, p.entry.id)
                LaborLines.Total -> Triple("", rate, "")
            }
        }
        groups.forEach { (key, list) ->
            val ids = list.map { it.entry.id }.distinct()
            val rate = list.first().entry.hourlyRateCents ?: 0
            val notes = if (style == LaborLines.Total) "" else list.map { it.entry.note.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("; ")
            val who = if (several) people[list.first().entry.memberId] else null
            fun line(label: String, time: Duration, cents: Long) {
                // Hours to two decimals, so hours × rate on the paper is exactly the amount next to it.
                val hundredths = roundDiv(time.inWholeSeconds * 100, 3600)
                if (hundredths == 0L) return
                out += Tables.line.new(company) {
                    kind = LineKind.LABOR
                    taskId = task?.id
                    date = key.first.ifEmpty { null }
                    description = listOfNotNull(label, who, notes.ifEmpty { null }).joinToString(" – ")
                    qty = hundredths * 10
                    unit = "hr"
                    unitPrice = centsToPrice(cents)
                    recalculate()
                } to ids
            }
            val overtime = list.fold(Duration.ZERO) { t, p -> t + p.overtime }
            line("Labor", list.fold(Duration.ZERO) { t, p -> t + p.worked } - overtime, rate)
            line("Overtime", overtime, roundDiv(rate * (list.first().entry.overtime?.percent ?: 100), 100))
        }
        entries.filter { it.mileageTenths > 0 }.groupBy { it.mileagePrice to it.mileageUnit }.forEach { (key, list) ->
            out += Tables.line.new(company) {
                kind = LineKind.MILEAGE
                taskId = task?.id
                description = "Mileage"
                qty = list.sumOf { it.mileageTenths } * 100
                unit = key.second
                unitPrice = key.first
                recalculate()
            } to list.map { it.id }
        }
        return out
    }
}
