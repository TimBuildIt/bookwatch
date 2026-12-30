package com.bookwatch.shared.domain

import com.bookwatch.shared.money.roundDiv
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.Credit
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Project
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.schema.TxnType
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link

/** One piece of income or spending, already split by category. Spending is positive; [income] says which it is. */
data class Flow(val date: String, val income: Boolean, val cents: Long, val categoryId: String?, val category: String, val partyId: String?, val projectId: String?, val assetId: String?, val companyId: String)

data class MoneySummary(val income: Long, val spending: Long, val salesTax: Long) { val profit get() = income - spending }

data class ProjectCost(val invoiced: Long, val purchases: Long, val labor: Long, val hoursMillis: Long, val unbilled: Long) {
    val cost get() = purchases + labor
    val profit get() = invoiced - cost
}

/** When income and spending count. Both are worked out from the same records, so a company can switch at any time. */
enum class Accounting(val key: String, val label: String, private val short: String, val hint: String) {
    Cash("cash", "Cash", "Income counts when it was received and spending when it was paid.", "Money counts when it moves: income on the day you are paid, spending on the day you pay. It is the simpler one and follows your bank account."),
    Accrual("accrual", "Accrual", "Invoices count on their own date, paid or not.", "Money counts when it is earned or owed: an invoice on its own date, even if the customer hasn't paid yet, and a purchase invoice on its date, even if you haven't paid it yet. It shows better how the work is going, but some of the profit may be money you don't have yet.");

    companion object {
        fun of(c: Company?) = entries.firstOrNull { it.key == c?.accounting } ?: Cash

        /** One line for under the statistics. */
        fun basis(a: Accounting) = "${a.label} accounting. ${a.short}"

        /** Shown under the setting, after what each one means. */
        const val EXAMPLE = "You finish a job in December and send an invoice for $1,000. The customer pays in January. With cash, that is income of the new year. With accrual, it is income of the old year."
        const val CHOOSING = "It only matters for invoices, yours or a supplier's, that aren't paid right away. Use the one your tax return uses. If you aren't sure which that is, ask your accountant."

        /** Shown before a company switches. */
        fun warning(to: Accounting) = "The statistics of every year are worked out again the ${to.label.lowercase()} way, closed years included, so income and profit will differ from what you saw before. Your records don't change, and you can switch back.\n\n" +
            "This doesn't change how you file your taxes. If you have already filed the other way, the IRS generally wants to approve a change first (Form 3115). Ask your accountant before you switch."
    }
}

/**
 * Where the money came from and went, cash or accrual as each company has it set. Sales tax isn't income; it is kept
 * apart as money owed to the state.
 */
class Reports(private val store: Store, private val time: TimeBook) {

    fun flows(companies: List<String>, from: String, toExclusive: String): Pair<List<Flow>, Long> {
        var tax = 0L
        val names = store.of(Tables.category, companies).associate { it.id to it.name }
        val docs = store.of(Tables.document, companies).associateBy { it.id }
        val splits = store.of(Tables.txnSplit, companies).groupBy { it.txnId }
        val billLines = store.of(Tables.line, companies, "document_id IN (SELECT id FROM document WHERE type = 'bill')").groupBy { it.documentId }
        val accrual = companies.filter { Accounting.of(store.get(Tables.company, it)) == Accounting.Accrual }.toSet()
        val credits = store.of(Tables.credit, companies)
        val taxes = taxParts(docs, store.of(Tables.txn, companies, "document_id IS NOT NULL"), credits)
        val out = ArrayList<Flow>()
        // Accrual: invoices and purchase invoices count themselves…
        docs.values.filter { it.companyId in accrual && counts(it) && it.date.orEmpty() >= from && it.date.orEmpty() < toExclusive }.forEach { d ->
            fun add(cents: Long, category: String?, project: String?, fallback: String) {
                if (cents != 0L) out += Flow(d.date!!, d.type == DocType.INVOICE, cents, category, names[category] ?: fallback, d.partyId, project ?: d.projectId, d.assetId, d.companyId)
            }
            if (d.type == DocType.INVOICE) { tax += d.taxCents; add(d.totalCents - d.taxCents, null, null, "Invoices") }
            else spread(d.totalCents, billLines[d.id].orEmpty().map { Triple(it.categoryId, it.projectId, it.amountCents) }) { c, p, cents -> add(cents, c, p, "Purchase invoices") }
        }
        store.of(Tables.txn, companies, "type != 'transfer' AND date >= ? AND date < ?", listOf(from, toExclusive), "date").forEach { t ->
            val doc = docs[t.documentId]
            // …so what was paid on them doesn't count again.
            if (t.companyId in accrual && doc != null && counts(doc)) return@forEach
            // Money given back on an invoice is less income, not spending; the other way around on a purchase invoice.
            val income = if (doc?.type == DocType.INVOICE) true else if (doc?.type == DocType.BILL) false else t.type == TxnType.INCOME
            val sign = if (doc != null && (doc.type == DocType.INVOICE || doc.type == DocType.BILL) && doc.signed(t) != t.amountCents) -1 else 1
            fun add(cents: Long, category: String?, project: String?, asset: String?, fallback: String = "No category") {
                if (cents != 0L) out += Flow(t.date, income, sign * cents, category, names[category] ?: fallback, t.partyId, project ?: t.projectId ?: doc?.projectId, asset ?: t.assetId, t.companyId)
            }
            val parts = splits[t.id].orEmpty()
            when {
                doc?.type == DocType.INVOICE -> {
                    val part = taxes[t.id] ?: 0
                    tax += part
                    add(t.amountCents - sign * part, t.categoryId, null, null, "Invoices")
                }
                parts.isNotEmpty() -> parts.forEach { add(it.amountCents, it.categoryId ?: t.categoryId, it.projectId, it.assetId) }
                doc?.type == DocType.BILL && t.categoryId == null -> spread(t.amountCents, billLines[doc.id].orEmpty().map { Triple(it.categoryId, it.projectId, it.amountCents) }) { c, p, cents -> add(cents, c, p, null, "Purchase invoices") }
                else -> add(t.amountCents, t.categoryId, null, null)
            }
        }
        // A credit moves what was received from one invoice to another. That is no new income, but only now is part of it sales tax.
        credits.filter { it.date >= from && it.date < toExclusive }.forEach { c ->
            listOf(c.fromDocumentId, c.toDocumentId).forEach { id ->
                val doc = docs[id]
                if (doc != null && doc.type == DocType.INVOICE && !(c.companyId in accrual && counts(doc))) {
                    val part = taxes[c.id + id] ?: 0
                    tax += part
                    val cents = doc.signed(c) - part
                    if (cents != 0L) out += Flow(c.date, true, cents, null, "Invoices", doc.partyId, doc.projectId, null, c.companyId)
                }
            }
        }
        return out to tax
    }

    /**
     * How much of each payment, refund and used credit is sales tax. An invoice's payments are taken in order and never
     * hold more tax than the invoice itself: what is paid too much has none until it is used for something.
     */
    private fun taxParts(docs: Map<String, Document>, txns: List<Txn>, credits: List<Credit>): Map<String, Long> {
        class Step(val key: String, val at: String, val made: Long, val cents: Long)
        val steps = HashMap<String, ArrayList<Step>>()
        fun step(d: Document?, key: String, at: String, made: Long, cents: Long) { if (d?.type == DocType.INVOICE) steps.getOrPut(d.id) { ArrayList() } += Step(key, at, made, cents) }
        txns.forEach { t -> docs[t.documentId]?.let { step(it, t.id, t.date, t.createdAt, it.signed(t)) } }
        credits.forEach { c -> listOf(c.fromDocumentId, c.toDocumentId).forEach { id -> docs[id]?.let { step(it, c.id + id, c.date, c.createdAt, it.signed(c)) } } }
        val out = HashMap<String, Long>()
        steps.forEach { (id, list) ->
            val d = docs.getValue(id)
            fun taxIn(paid: Long) = if (d.totalCents == 0L) 0 else roundDiv(paid.coerceIn(minOf(d.totalCents, 0), maxOf(d.totalCents, 0)) * d.taxCents, d.totalCents)
            var paid = 0L
            list.sortedWith(compareBy({ it.at }, { it.made })).forEach { s -> out[s.key] = taxIn(paid + s.cents) - taxIn(paid); paid += s.cents }
        }
        return out
    }

    /** Whether a document is income or spending of its own under accrual accounting. */
    private fun counts(d: Document) = d.type == DocType.INVOICE && d.status !in listOf("draft", "cancelled") || d.type == DocType.BILL && d.status != "cancelled"

    /** What the numbers of [companies] mean, for under the statistics. */
    fun basis(companies: List<String>): String {
        val by = companies.groupBy { Accounting.of(store.get(Tables.company, it)) }
        val blind = by[Accounting.Accrual].orEmpty().any { id -> store.link(id)?.accessRules()?.let { !it.view(Area.Sales) || !it.view(Area.Purchasing) } == true }
        val text = if (by.size < 2) by.keys.firstOrNull()?.let(Accounting::basis).orEmpty()
        else Accounting.entries.joinToString(" ") { a -> "${a.label} accounting for ${by[a].orEmpty().map { store.get(Tables.company, it)?.name.orEmpty() }.sorted().joinToString(", ")}." }
        return text + (if (blind) " You can't see all invoices here, so payments are counted for those instead." else "") + " Sales tax isn't income."
    }

    /** Shares a payment over the lines it paid for, to the cent. */
    private fun spread(amount: Long, lines: List<Triple<String?, String?, Long>>, add: (String?, String?, Long) -> Unit) {
        val groups = lines.groupBy { it.first to it.second }.mapValues { (_, l) -> l.sumOf { it.third } }.filterValues { it > 0 }
        val total = groups.values.sum()
        if (total == 0L) return add(null, null, amount)
        var left = amount
        groups.entries.forEachIndexed { i, (k, v) ->
            val share = if (i == groups.size - 1) left else roundDiv(amount * v, total)
            left -= share
            add(k.first, k.second, share)
        }
    }

    fun summary(companies: List<String>, from: String, toExclusive: String): MoneySummary {
        val (flows, tax) = flows(companies, from, toExclusive)
        return summary(flows, tax)
    }

    fun summary(flows: List<Flow>, tax: Long) = MoneySummary(flows.filter { it.income }.sumOf { it.cents }, flows.filter { !it.income }.sumOf { it.cents }, tax)

    /** Unpaid invoices (or purchase invoices) and what is still open on each. */
    fun open(companies: List<String>, type: String): List<Pair<Document, Long>> {
        val paid = store.of(Tables.txn, companies, "document_id IS NOT NULL").groupBy { it.documentId }
        val credits = store.of(Tables.credit, companies)
        return store.of(Tables.document, companies, "type = ? AND status IN ('sent', 'partial', 'open')", listOf(type), "due_on")
            .map { d -> d to d.stillOpen(paid[d.id].orEmpty().sumOf { d.signed(it) } + credits.sumOf { d.signed(it) }) }.filter { it.second > 0 }
    }

    /**
     * What a project brought in and cost, counted when it was billed rather than paid. Purchase invoices count by
     * their lines, and paying one isn't counted again. Hours cost what the person is paid.
     */
    fun project(p: Project, billing: Billing, periods: com.bookwatch.shared.time.Periods): ProjectCost {
        val c = listOf(p.companyId)
        val orders = store.of(Tables.document, c, "type = 'work_order' AND project_id = ?", listOf(p.id))
        val invoiced = store.of(Tables.document, c, "type = 'invoice' AND project_id = ? AND status NOT IN ('draft', 'cancelled')", listOf(p.id)).sumOf { it.totalCents - it.taxCents }
        val bills = store.of(Tables.document, c, "type = 'bill' AND status != 'cancelled'").associateBy { it.id }
        val billed = store.of(Tables.line, c, "document_id IN (SELECT id FROM document WHERE type = 'bill')")
            .filter { l -> bills[l.documentId]?.let { (l.projectId ?: it.projectId) == p.id } == true }.sumOf { it.amountCents }
        val mine = orders.map { it.id }.toSet()
        val splits = store.of(Tables.txnSplit, c).groupBy { it.txnId }
        val spent = store.of(Tables.txn, c, "type != 'transfer' AND document_id IS NULL").sumOf { t ->
            val sign = if (t.type == TxnType.EXPENSE) 1 else -1
            val whole = t.projectId == p.id || t.workOrderId in mine
            val parts = splits[t.id].orEmpty()
            sign * if (parts.isEmpty()) (if (whole) t.amountCents else 0) else parts.sumOf { s -> if (s.projectId == p.id || s.projectId == null && whole) s.amountCents else 0 }
        }
        val pay = store.of(Tables.member, c).associate { it.id to it.payCents }
        val worked = time.worked(store.of(Tables.timeEntry, c, "project_id = ? AND end_at IS NOT NULL", listOf(p.id)))
        val now = kotlinx.datetime.Clock.System.now()
        var labor = 0L
        var millis = 0L
        worked.forEach { w ->
            val d = w.worked(now)
            millis += d.inWholeMilliseconds
            labor += roundDiv(d.inWholeSeconds * (pay[w.memberId] ?: 0), 3600)
        }
        return ProjectCost(invoiced, billed + spent, labor, millis, orders.filter { it.status != "cancelled" && it.status != "invoiced" }.sumOf { billing.unbilledValue(it, periods) })
    }
}
