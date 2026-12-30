package com.bookwatch.shared.domain

import com.bookwatch.shared.money.lineAmount
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.LineKind
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TxnType
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Brings a Timewatch export into one company here: clients become customers, projects become work orders with their
 * tasks inside (a company that got them the older way, as projects with work orders, keeps getting them so), and entries,
 * rates, invoices and payments come along with their amounts as they were. Rows keep their ids, so importing the same
 * file again adds only what is new. [rows] reads a table of the export; a table it doesn't have is empty.
 */
class TimewatchImport(private val store: Store, private val company: String, private val zone: TimeZone, private val rows: (String) -> List<Map<String, Any?>>) {
    class Result(val customers: Int, val orders: Int, val entries: Int, val invoices: Int)

    private fun Map<String, Any?>.str(k: String) = this[k] as? String
    private fun Map<String, Any?>.num(k: String) = this[k] as? Long
    private fun Map<String, Any?>.on(k: String) = num(k) == 1L
    private fun live(table: String) = rows(table).filter { it.num("deleted_at") == null }
    private fun day(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone).date.toString()
    private fun isNew(t: com.bookwatch.shared.schema.TableDef<*>, id: String?) = id != null && store.get(t, id) == null

    fun run(): Result = store.tx {
        val me = store.link(company)?.memberId
        var customers = 0; var orders = 0; var entries = 0; var invoices = 0

        // Deleted rates still have entries that name them; the entries carry their own copy of the price.
        live("rate").filter { isNew(Tables.rate, it.str("id")) }.forEach { r ->
            store.save(Tables.rate.new(company, r.str("id")!!) {
                name = r.str("name").orEmpty(); hourlyCents = r.num("hourly_cents") ?: 0
                overtimeDailyMinutes = r.num("overtime_daily_minutes"); overtimeWeeklyMinutes = r.num("overtime_weekly_minutes"); overtimePercent = r.num("overtime_percent") ?: 150
            })
        }
        live("tax_rate").filter { isNew(Tables.taxRate, it.str("id")) }.forEach { r ->
            store.save(Tables.taxRate.new(company, r.str("id")!!) { name = r.str("name").orEmpty(); percent = r.num("percent_thousandths") ?: 0 })
        }
        // Clients deleted there can still have invoices, so they come along archived.
        rows("client").filter { isNew(Tables.party, it.str("id")) }.forEach { r ->
            customers++
            store.save(Tables.party.new(company, r.str("id")!!) {
                name = r.str("name").orEmpty(); isCustomer = true; address = r.str("address").orEmpty(); phone = r.str("phone").orEmpty(); email = r.str("email").orEmpty()
                notes = r.str("notes").orEmpty(); rateId = r.str("default_rate_id"); archived = r.on("archived") || r.num("deleted_at") != null
            })
        }
        val projects = rows("project").associateBy { it.str("id") }
        val older = projects.keys.any { store.get(Tables.project, it) != null }
        if (older) projects.values.filter { isNew(Tables.project, it.str("id")) }.forEach { r ->
            store.save(Tables.project.new(company, r.str("id")!!) {
                name = r.str("name").orEmpty(); partyId = r.str("client_id"); archived = r.on("archived") || r.num("deleted_at") != null
                status = if (archived) "closed" else "active"
            })
        }
        val times = live("time_entry")
        val firstUse = times.groupBy { it.str("task_id") }.mapValues { (_, l) -> l.minOf { it.num("start_at")!! } }
        val inside = if (older) emptyList() else rows("task").filter { it.str("project_id") in projects }
        if (!older) projects.values.filter { p -> isNew(Tables.document, p.str("id")) && (p.num("deleted_at") == null || times.any { it.str("project_id") == p.str("id") }) }.forEach { r ->
            orders++
            store.save(Tables.document.new(company, r.str("id")!!) {
                type = DocType.WORK_ORDER
                number = Documents(store) { todayIso(zone) }.nextNumber(company, DocType.WORK_ORDER)
                title = r.str("name").orEmpty(); partyId = r.str("client_id"); rateId = r.str("default_rate_id")
                date = day(times.filter { it.str("project_id") == id }.minOfOrNull { it.num("start_at")!! } ?: r.num("created_at") ?: 0)
                status = if (r.on("archived") || r.num("deleted_at") != null) "done" else "open"
            })
        }
        inside.filter { isNew(Tables.task, it.str("id")) && (it.num("deleted_at") == null || it.str("id") in firstUse) && store.get(Tables.document, it.str("project_id")) != null }.forEachIndexed { i, r ->
            store.save(Tables.task.new(company, r.str("id")!!) {
                documentId = r.str("project_id")!!; name = r.str("name").orEmpty(); position = i.toLong(); rateId = r.str("default_rate_id")
                done = r.on("archived") || r.num("deleted_at") != null
            })
        }
        val nested = inside.map { it.str("id") }.toSet()
        rows("task").filter { it.str("id") !in nested && isNew(Tables.document, it.str("id")) && (it.num("deleted_at") == null || it.str("id") in firstUse) }.forEach { r ->
            orders++
            val project = projects[r.str("project_id")]
            store.save(Tables.document.new(company, r.str("id")!!) {
                type = DocType.WORK_ORDER
                number = Documents(store) { todayIso(zone) }.nextNumber(company, DocType.WORK_ORDER)
                title = r.str("name").orEmpty(); projectId = r.str("project_id"); partyId = project?.str("client_id")
                rateId = r.str("default_rate_id") ?: project?.str("default_rate_id")
                date = day(firstUse[r.str("id")] ?: r.num("created_at") ?: 0)
                status = if (r.on("archived") || project?.on("archived") == true || r.num("deleted_at") != null) "done" else "open"
            })
        }

        val pauses = live("time_pause").groupBy { it.str("entry_id") }
        fun worth(r: Map<String, Any?>): Long {
            r.num("locked_amount_cents")?.let { return it }
            val start = r.num("start_at")!!
            val off = pauses[r.str("id")].orEmpty().sumOf { (it.num("end_at") ?: it.num("start_at")!!) - it.num("start_at")!! } + (r.num("break_minutes") ?: 0) * 60_000
            val seconds = (((r.num("end_at") ?: start) - start - off) / 1000).coerceAtLeast(0)
            return (seconds * (r.num("hourly_rate_cents") ?: 0) + 1800) / 3600 + com.bookwatch.shared.money.roundDiv((r.num("mileage_tenths") ?: 0) * (r.num("mills_per_mile") ?: 0), 100)
        }
        val wanted = times.filter { isNew(Tables.timeEntry, it.str("id")) }

        val payments = live("invoice_payment").groupBy { it.str("invoice_id") }
        val items = live("invoice_item").groupBy { it.str("invoice_id") }
        val billed = live("invoice").associateBy { it.str("id")!! }
        billed.values.filter { isNew(Tables.document, it.str("id")) }.forEach { r ->
            invoices++
            val id = r.str("id")!!
            val lines = items[id].orEmpty()
            val total = r.num("total_cents") ?: 0
            val adjust = r.num("adjust_cents") ?: 0
            val tax = r.num("tax_cents") ?: 0
            val doc = Tables.document.new(company, id) {
                type = DocType.INVOICE; number = r.str("number").orEmpty(); partyId = r.str("client_id"); date = r.str("issued_on"); dueOn = date
                notes = r.str("note").orEmpty(); totalCents = total; taxCents = tax
                taxRateId = r.str("tax_rate_id"); taxPercent = r.num("tax_percent_thousandths") ?: 0
                status = "sent"
            }
            store.save(doc)
            val labor = total - lines.sumOf { it.num("amount_cents") ?: 0 } - tax - adjust
            var at = 0L
            if (labor != 0L) line(doc, at++, LineKind.LABOR, "Labor", 1000, labor * 100, 0, labor, r.on("tax_on_time"))
            lines.forEach { line(doc, at++, LineKind.OTHER, it.str("description").orEmpty(), it.num("quantity_thousandths") ?: 1000, (it.num("unit_cents") ?: 0) * 100, it.num("markup_thousandths") ?: 0, it.num("amount_cents") ?: 0, it.on("taxable")) }
            if (adjust != 0L) line(doc, at, LineKind.OTHER, "Rounding", 1000, adjust * 100, 0, adjust, false)
            payments[id].orEmpty().forEach { p -> pay(doc, p.str("id")!!, p.str("paid_on")!!, p.num("amount_cents") ?: 0, p.str("check_number").orEmpty(), p.str("note").orEmpty()) }
            if (r.str("status") == "paid" && payments[id].isNullOrEmpty() && total > 0) pay(doc, null, r.str("paid_on") ?: r.str("issued_on")!!, total, r.str("check_number").orEmpty(), r.str("paid_note").orEmpty())
            Documents(store) { todayIso(zone) }.refreshStatus(id)
        }
        // Timewatch can mark time invoiced or paid without an invoice. Here that is always an invoice, so it gets one per client and month.
        val loose = wanted.filter { it.str("billing_status") != "unbilled" && it.str("invoice_id") !in billed }
            .groupBy { Triple(it.str("client_id"), it.str("billing_status"), day(it.num("start_at")!!).take(7)) }
            .flatMap { (k, list) ->
                invoices++
                val sum = list.sumOf(::worth)
                val doc = Tables.document.new(company) {
                    type = DocType.INVOICE; number = "TW-${k.third}${if (k.second == "paid") "" else "-open"}"; partyId = k.first; date = list.maxOf { day(it.num("start_at")!!) }; dueOn = date
                    notes = "From Timewatch: time that was marked ${k.second} there without an invoice."; totalCents = sum; status = "sent"
                }
                store.save(doc)
                line(doc, 0, LineKind.LABOR, "Labor", 1000, sum * 100, 0, sum, false)
                if (k.second == "paid" && sum > 0) pay(doc, null, doc.date!!, sum, "", "")
                Documents(store) { todayIso(zone) }.refreshStatus(doc.id)
                list.map { it.str("id") to doc.id }
            }.toMap()

        wanted.forEach { r ->
            entries++
            val id = r.str("id")!!
            store.save(Tables.timeEntry.new(company, id) {
                memberId = me; startAt = r.num("start_at")!!; endAt = r.num("end_at") ?: startAt; note = r.str("note").orEmpty(); breakMinutes = r.num("break_minutes") ?: 0
                partyId = r.str("client_id")
                if (older) { projectId = r.str("project_id"); workOrderId = r.str("task_id") }
                else if (r.str("task_id") in nested || r.str("task_id") == null) { workOrderId = r.str("project_id"); taskId = r.str("task_id") } else workOrderId = r.str("task_id")
                rateId = r.str("rate_id"); rateCents = r.num("hourly_rate_cents")
                overtimeDailyMinutes = r.num("overtime_daily_minutes"); overtimeWeeklyMinutes = r.num("overtime_weekly_minutes"); overtimePercent = r.num("overtime_percent")
                mileageTenths = r.num("mileage_tenths") ?: 0; mileagePrice = (r.num("mills_per_mile") ?: 0) * 10
                invoiceId = r.str("invoice_id")?.takeIf { it in billed } ?: loose[id]
                if (invoiceId != null) lockedCents = worth(r)
                importKey = "timewatch:$id"
            })
            pauses[id].orEmpty().filter { isNew(Tables.timePause, it.str("id")) }.forEach { p ->
                store.save(Tables.timePause.new(company, p.str("id")!!) { entryId = id; startAt = p.num("start_at")!!; endAt = p.num("end_at") ?: startAt })
            }
        }
        Result(customers, orders, entries, invoices)
    }

    private fun line(doc: Document, at: Long, kind: String, text: String, qty: Long, price: Long, markup: Long, cents: Long, taxed: Boolean) {
        // An amount that was rounded differently there is kept exactly, as one piece.
        val exact = lineAmount(qty, price, markup) == cents
        store.save(Tables.line.new(company) {
            documentId = doc.id; position = at; this.kind = kind; description = text; taxable = taxed; amountCents = cents
            this.qty = if (exact) qty else 1000; unitPrice = if (exact) price else cents * 100; markupPercent = if (exact) markup else 0
        })
    }

    /** No account: the money came in before this company's opening balances. */
    private fun pay(doc: Document, id: String?, on: String, cents: Long, check: String, note: String) {
        store.save(Tables.txn.new(company, id ?: com.bookwatch.shared.schema.newId()) {
            type = TxnType.INCOME; date = on; partyId = doc.partyId; amountCents = cents; documentId = doc.id; checkNumber = check; memo = note.ifBlank { "Invoice ${doc.number}" }; importKey = "timewatch"
        })
    }
}
