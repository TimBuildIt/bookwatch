package com.bookwatch.shared.domain

import com.bookwatch.shared.money.lineAmount
import com.bookwatch.shared.money.percentOf
import com.bookwatch.shared.money.roundDiv
import com.bookwatch.shared.schema.Credit
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.LineKind
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Task
import com.bookwatch.shared.schema.TaxRate
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.schema.TxnType
import com.bookwatch.shared.store.Store

/** What each kind of document is called and which statuses it goes through. */
enum class DocKind(val type: String, val label: String, val plural: String, val prefix: String, val statuses: List<Pair<String, String>>, val next: List<String>) {
    Quote(DocType.QUOTE, "Quote", "Quotes", "Q", listOf("draft" to "Draft", "sent" to "Sent", "accepted" to "Accepted", "declined" to "Declined"), listOf(DocType.WORK_ORDER, DocType.INVOICE)),
    WorkOrder(
        DocType.WORK_ORDER, "Work order", "Work orders", "WO",
        listOf("open" to "Open", "in_progress" to "In progress", "on_hold" to "On hold", "done" to "Done, not invoiced", "invoiced" to "Invoiced", "cancelled" to "Cancelled"),
        listOf(DocType.INVOICE, DocType.QUOTE, DocType.PURCHASE_ORDER),
    ),
    Invoice(
        DocType.INVOICE, "Invoice", "Invoices", "INV",
        listOf("draft" to "Draft", "sent" to "Sent", "partial" to "Partly paid", "paid" to "Paid", "cancelled" to "Cancelled"), listOf(DocType.WORK_ORDER, DocType.QUOTE),
    ),
    PurchaseOrder(
        DocType.PURCHASE_ORDER, "Purchase order", "Purchase orders", "PO",
        listOf("draft" to "Draft", "ordered" to "Ordered", "partial" to "Partly received", "received" to "Received", "cancelled" to "Cancelled"),
        listOf(DocType.GOODS_RECEIPT, DocType.BILL),
    ),
    GoodsReceipt(DocType.GOODS_RECEIPT, "Goods receipt", "Goods receipts", "GR", listOf("received" to "Received", "cancelled" to "Cancelled"), listOf(DocType.BILL)),
    Bill(
        DocType.BILL, "Purchase invoice", "Purchase invoices", "PI",
        listOf("open" to "To pay", "partial" to "Partly paid", "paid" to "Paid", "cancelled" to "Cancelled"), emptyList(),
    );

    val sales get() = type in DocType.SALES
    val hasPayments get() = this == Invoice || this == Bill
    fun statusLabel(s: String) = statuses.firstOrNull { it.first == s }?.second ?: s

    companion object {
        fun of(type: String) = entries.first { it.type == type }
    }
}

data class Totals(val subtotal: Long, val taxable: Long, val discount: Long, val tax: Long) {
    val total get() = subtotal - discount + tax
}

/** The discount comes off taxable and untaxed lines alike, so only its share of the taxable part lowers the tax. */
fun totalsOf(lines: List<Line>, taxPercent: Long, discount: Long): Totals {
    val subtotal = lines.sumOf { it.amountCents }
    val taxable = lines.filter { it.taxable }.sumOf { it.amountCents }
    val off = if (subtotal == 0L) 0L else roundDiv(discount * taxable, subtotal)
    return Totals(subtotal, taxable, discount, percentOf(taxable - off, taxPercent))
}

fun Line.recalculate(): Line = apply { amountCents = lineAmount(qty, unitPrice, markupPercent) }

/** What a document is called in pickers and lists: what it is about and for whom, and its number last. */
fun Document.label(party: String?): String {
    val about = title.ifBlank { description.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60).orEmpty() }
    return listOf(about, party.orEmpty(), if (about.isEmpty()) date?.let(::shortDay).orEmpty() else "", number).filter { it.isNotBlank() }.joinToString(" · ")
}

/** The lines of each task, in the order of [tasks]; the ones without a task come first, under null. */
fun List<Line>.byTask(tasks: List<Task>): List<Pair<Task?, List<Line>>> {
    val known = tasks.associateBy { it.id }; val groups = groupBy { known[it.taskId] }
    return (listOf<Task?>(null) + tasks).mapNotNull { t -> groups[t]?.let { t to it } }
}

/** What a payment or refund changes on what was paid for [this]: a refund on an invoice is an expense, and the other way around on a purchase invoice. */
fun Document.signed(t: Txn): Long = if (t.type == (if (type == DocType.BILL) TxnType.EXPENSE else TxnType.INCOME)) t.amountCents else -t.amountCents

/** The same for a credit: it comes in on the invoice it was used for and leaves the one it came from. */
fun Document.signed(c: Credit): Long = (if (c.toDocumentId == id) c.amountCents else 0) - (if (c.fromDocumentId == id) c.amountCents else 0)

/** What has to be paid in all. Below zero on a credit note, and nothing any more once cancelled. */
val Document.owedCents: Long get() = when (status) { "cancelled" -> 0; "draft" -> totalCents.coerceAtLeast(0); else -> totalCents }

/** A credit note is an invoice below zero: what the customer gets back. */
val Document.isCreditNote: Boolean get() = DocKind.of(type).hasPayments && totalCents < 0

/** What the customer still has coming from this one, once [paid] of it is paid. */
fun Document.leftOver(paid: Long): Long = (paid - owedCents).coerceAtLeast(0)
fun Document.stillOpen(paid: Long): Long = (owedCents - paid).coerceAtLeast(0)

/** What a status is called on this very document: a credit note isn't paid but used up. */
fun Document.statusText(): String = when {
    !isCreditNote -> DocKind.of(type).statusLabel(status)
    status == "paid" -> "Used"
    status == "partial" -> "Partly used"
    status == "sent" || status == "open" -> "Credit left"
    else -> DocKind.of(type).statusLabel(status)
}

class Documents(private val store: Store, private val today: () -> String) {

    fun lines(documentId: String): List<Line> = store.list(Tables.line, "document_id = ?", listOf(documentId), "position, created_at")

    /** The parts a work order is split into. */
    fun tasks(documentId: String): List<Task> = store.list(Tables.task, "document_id = ?", listOf(documentId), "position, created_at")

    /** The tasks to show on any document: its own, and those its lines brought along from a work order. */
    fun shownTasks(doc: Document): List<Task> = tasks(doc.id).let { own -> own + tasksOf(lines(doc.id)).filter { t -> own.none { it.id == t.id } } }

    /** The tasks that [lines] are under. */
    fun tasksOf(lines: List<Line>): List<Task> = lines.mapNotNull { it.taskId }.distinct().mapNotNull { store.get(Tables.task, it) }

    /** Adds a task to a work order, or finds the one that already has this name. */
    fun addTask(order: Document, name: String): Task {
        if (name.isBlank()) throw BookException("Give the group a name.")
        val have = tasks(order.id)
        return have.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: Tables.task.new(order.companyId) {
            documentId = order.id; this.name = name.trim(); position = (have.maxOfOrNull { it.position } ?: -1) + 1
        }.also { store.save(it) }
    }

    /** One past the highest number in use, keeping its style: after INV-0042 comes INV-0043. */
    fun nextNumber(company: String, type: String): String {
        val prefix = DocKind.of(type).prefix
        val last = store.of(Tables.document, listOf(company), "type = ?", listOf(type))
            .mapNotNull { d -> Regex("""^(.*?)(\d+)$""").find(d.number)?.let { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[2].toLongOrNull() ?: return@mapNotNull null) } }
            .maxByOrNull { it.third } ?: return "$prefix-0001"
        return last.first + (last.third + 1).toString().padStart(last.second.length, '0')
    }

    /** Two phones without a connection can pick the same number; this is how it gets noticed. */
    fun numberTaken(doc: Document): Boolean = doc.number.isNotBlank() && store.of(
        Tables.document, listOf(doc.companyId), "type = ? AND number = ? AND id != ?", listOf(doc.type, doc.number.trim(), doc.id),
    ).isNotEmpty()

    /** [usualTax] is off for documents that take over the tax of another one. */
    fun new(company: String, type: String, usualTax: Boolean = true, fill: Document.() -> Unit = {}): Document = Tables.document.new(company) {
        this.type = type
        status = DocKind.of(type).statuses.first().first
        number = nextNumber(company, type)
        date = today()
        val c = store.get(Tables.company, company)
        if (type == DocType.QUOTE || type == DocType.INVOICE) {
            terms = (if (type == DocType.QUOTE) c?.quoteTerms else c?.invoiceTerms).orEmpty()
        }
        fill()
        if (usualTax && DocKind.of(type).sales) setTax(this, usualTax(company, partyId))
        setDue(this)
    }

    /** The sales tax a customer gets unless something else is picked. */
    fun usualTax(company: String, partyId: String?): String? =
        (store.get(Tables.party, partyId)?.taxRateId ?: store.get(Tables.company, company)?.taxRateId)?.takeIf { store.get(Tables.taxRate, it)?.deletedAt == null }

    /** Whether [rate] applies to this kind of line. A person can still decide otherwise for a single line. */
    fun taxed(rate: TaxRate?, l: Line): Boolean = rate != null && when (l.kind) {
        LineKind.LABOR -> rate.taxLabor
        LineKind.MILEAGE -> rate.taxMileage
        LineKind.EXPENSE -> rate.taxPurchases
        else -> rate.taxMaterials && store.get(Tables.item, l.itemId)?.taxable != false
    }

    /** Another tax was picked: its percentage, and what it applies to. */
    fun retax(doc: Document, lines: List<Line>, taxRateId: String?) {
        setTax(doc, taxRateId)
        val rate = store.get(Tables.taxRate, doc.taxRateId)
        lines.forEach { it.taxable = taxed(rate, it) }
    }

    /** Before saving an edited document: its tax stays as it was, even if the rate changed since, unless another tax or customer was picked. */
    fun checkTax(doc: Document) {
        val old = store.get(Tables.document, doc.id)
            // A credit note gives back the tax that was charged, not what the rate is now.
            ?: store.get(Tables.document, doc.sourceId)?.takeIf { it.type == doc.type }
        if (old != null && old.taxRateId == doc.taxRateId && old.partyId == doc.partyId) doc.taxPercent = old.taxPercent else setTax(doc, doc.taxRateId)
    }

    fun setTax(doc: Document, taxRateId: String?) {
        val exempt = store.get(Tables.party, doc.partyId)?.taxExempt == true
        val rate = if (exempt) null else store.get(Tables.taxRate, taxRateId)
        doc.taxRateId = rate?.id
        doc.taxPercent = rate?.percent ?: 0
    }

    fun setDue(doc: Document) {
        if (doc.type != DocType.INVOICE && doc.type != DocType.BILL) return
        val days = store.get(Tables.party, doc.partyId)?.dueDays ?: if (doc.type == DocType.INVOICE) store.get(Tables.company, doc.companyId)?.dueDays else 30
        doc.dueOn = doc.date?.let { addDays(it, (days ?: 30).toInt()) }
    }

    /** Saves a document with exactly these [lines]; ones it had before and that are missing now are deleted. [added] are tasks made while editing it. */
    fun save(doc: Document, lines: List<Line>, added: List<Task> = emptyList()) = store.tx {
        added.filter { it.name.isNotBlank() }.forEach { it.documentId = doc.id; it.position = (tasks(doc.id).maxOfOrNull { t -> t.position } ?: -1) + 1; store.save(it) }
        val before = lines(doc.id)
        val sources = (before + lines).mapNotNull { it.sourceLineId }.toSet()
        val keep = lines.map { it.id }.toSet()
        before.filter { it.id !in keep }.forEach { gone ->
            store.delete(gone)
            store.list(Tables.timeEntry, "invoice_line_id = ?", listOf(gone.id)).forEach { it.invoiceId = null; it.invoiceLineId = null; it.lockedCents = null; store.save(it) }
        }
        // On a work order only its own tasks count, so a line from a quote or another work order gets one of the same name. Other documents keep the one their line came from.
        val own = if (doc.type == DocType.WORK_ORDER) tasks(doc.id).associate { it.id to it.id }.toMutableMap<String, String?>() else null
        lines.forEachIndexed { i, l ->
            if (own != null) l.taskId = l.taskId?.let { id -> own.getOrPut(id) { store.get(Tables.task, id)?.takeIf { it.deletedAt == null && it.companyId == doc.companyId }?.let { addTask(doc, it.name).id } } } 
            l.documentId = doc.id; l.position = i.toLong(); store.save(l)
        }
        val t = totalsOf(lines, doc.taxPercent, doc.discountCents)
        // A title made from the lines follows them until a person types their own.
        if (doc.title.isBlank() || before.isNotEmpty() && doc.title == ReceiptParser.summary(before.map { it.description to it.amountCents })) doc.title = ReceiptParser.summary(lines.map { it.description to it.amountCents })
        doc.totalCents = t.total
        doc.taxCents = t.tax
        if (DocKind.of(doc.type).hasPayments) doc.status = paymentStatus(doc)
        store.save(doc)
        refreshSources(sources)
    }

    // ---- Converting

    /** How much of each line of [doc] hasn't been carried over to a document of [type] yet. */
    fun remaining(doc: Document, type: String): Map<String, Long> {
        val lines = lines(doc.id)
        if (lines.isEmpty()) return emptyMap()
        val used = store.list(
            Tables.line,
            "source_line_id IN (SELECT id FROM line WHERE document_id = ?) AND document_id IN (SELECT id FROM document WHERE type = ? AND status != 'cancelled' AND deleted_at IS NULL)",
            listOf(doc.id, type),
        ).groupBy { it.sourceLineId!! }.mapValues { (_, l) -> l.sumOf { it.qty } }
        return lines.associate { it.id to (it.qty - (used[it.id] ?: 0)) }
    }

    /**
     * A new, unsaved document made from [doc] with whatever is left on it. Work orders are invoiced through
     * [Billing] instead, which also adds the time and purchases.
     */
    fun convert(doc: Document, type: String): Pair<Document, List<Line>> {
        val left = remaining(doc, type)
        val toSupplier = type in DocType.PURCHASING
        val fromSupplier = doc.type in DocType.PURCHASING
        val made = new(doc.companyId, type, usualTax = toSupplier != fromSupplier) {
            partyId = if (toSupplier == fromSupplier) doc.partyId else null
            projectId = doc.projectId
            title = doc.title
            description = doc.description
            siteAddress = doc.siteAddress
            assetId = doc.assetId
            rateId = doc.rateId
            notes = doc.notes
            sourceId = doc.id
            if (toSupplier == fromSupplier) {
                taxRateId = doc.taxRateId
                taxPercent = doc.taxPercent
                discountCents = doc.discountCents
                poNumber = doc.poNumber
                meter = doc.meter
                meterUnit = doc.meterUnit
            }
        }
        val lines = lines(doc.id).filter { (left[it.id] ?: 0) > 0 }.map { l ->
            Tables.line.new(doc.companyId) {
                val own = id
                values.putAll(l.values)
                id = own
                documentId = made.id
                sourceLineId = l.id
                qty = left.getValue(l.id)
                if (toSupplier && !fromSupplier) {
                    // Buying what a job needs: at our cost, not the customer's price.
                    unitPrice = store.list(Tables.itemVendor, "item_id = ?", listOf(l.itemId ?: ""), "last_on DESC").firstOrNull()?.price ?: l.unitCost
                    markupPercent = 0
                    projectId = doc.projectId
                }
                recalculate()
            }
        }
        // Work order → purchase order only buys things.
        return made to if (toSupplier && !fromSupplier) lines.filter { it.kind == "item" || it.kind == "other" } else lines
    }

    /**
     * A new, unsaved credit note for (part of) an invoice: the same lines, taken back. What it comes to can be paid out or
     * used on another invoice. It is an invoice below zero, so reports, stock and older apps count it right.
     */
    fun creditNote(doc: Document): Pair<Document, List<Line>> {
        if (!DocKind.of(doc.type).hasPayments || doc.totalCents <= 0) throw BookException("Only an invoice can be credited.")
        val made = new(doc.companyId, doc.type, usualTax = false) {
            partyId = doc.partyId; projectId = doc.projectId; assetId = doc.assetId; siteAddress = doc.siteAddress; poNumber = doc.poNumber; theirNumber = doc.theirNumber
            title = "Credit for ${doc.number}"
            sourceId = doc.id
            taxRateId = doc.taxRateId; taxPercent = doc.taxPercent; discountCents = -doc.discountCents
            status = if (doc.type == DocType.BILL) "open" else "sent"
        }
        made.dueOn = null
        return made to lines(doc.id).filter { it.amountCents != 0L }.map { l ->
            Tables.line.new(doc.companyId) {
                val own = id
                values.putAll(l.values)
                id = own; documentId = made.id
                // Not a part of the work order any more, and the purchase behind it stays billed.
                sourceLineId = null; sourceTxnId = null
                qty = -l.qty
                recalculate()
            }
        }
    }

    /** Takes lines off a document because they were moved to another one. */
    fun takeLines(doc: Document, ids: Set<String>) = store.tx {
        if (ids.any { store.list(Tables.timeEntry, "invoice_line_id = ?", listOf(it)).isNotEmpty() }) throw BookException("These hours belong to ${doc.number}. Copy the line instead of cutting it.")
        save(doc, lines(doc.id).filter { it.id !in ids })
    }

    /** Moves the documents these lines came from along: a quote is accepted, an order is received, a job invoiced. */
    fun refreshSources(lineIds: Set<String>) {
        lineIds.mapNotNull { store.get(Tables.line, it)?.documentId }.toSet().mapNotNull { store.get(Tables.document, it) }.filter { it.deletedAt == null }.forEach { src ->
            val next = when (src.type) {
                DocType.PURCHASE_ORDER -> if (src.status == "cancelled") src.status else {
                    val left = remaining(src, DocType.GOODS_RECEIPT)
                    val any = lines(src.id).any { left.getValue(it.id) < it.qty }
                    if (left.values.all { it <= 0 }) "received" else if (any) "partial" else if (src.status == "draft") "draft" else "ordered"
                }
                DocType.QUOTE -> if (src.status == "draft" || src.status == "sent") "accepted" else src.status
                else -> src.status
            }
            if (next != src.status) { src.status = next; store.save(src) }
        }
    }

    // ---- Payments

    fun payments(documentId: String): List<Txn> = store.list(Tables.txn, "document_id = ?", listOf(documentId), "date, created_at")

    /** Credit that was used on this invoice or taken from it. */
    fun credits(documentId: String): List<Credit> = store.list(Tables.credit, "to_document_id = ? OR from_document_id = ?", listOf(documentId, documentId), "date, created_at")

    /** Payments less refunds, with the credit used on it and taken from it. */
    fun paidCents(doc: Document): Long = payments(doc.id).sumOf { doc.signed(it) } + credits(doc.id).sumOf { doc.signed(it) }

    /** What was paid for every invoice (or purchase invoice) of [companies]. */
    private fun allPaid(companies: List<String>, type: String): List<Pair<Document, Long>> {
        val txns = store.of(Tables.txn, companies, "document_id IS NOT NULL").groupBy { it.documentId }
        val credits = store.of(Tables.credit, companies)
        val into = credits.groupBy { it.toDocumentId }; val from = credits.groupBy { it.fromDocumentId }
        return store.of(Tables.document, companies, "type = ?", listOf(type), "date, created_at")
            .map { d -> d to txns[d.id].orEmpty().sumOf { d.signed(it) } + (into[d.id].orEmpty() + from[d.id].orEmpty()).sumOf { d.signed(it) } }
    }

    /** The invoices that were paid too much and the credit notes with something left, oldest first, and how much. */
    fun creditLeft(companies: List<String>, type: String = DocType.INVOICE): List<Pair<Document, Long>> =
        allPaid(companies, type).map { (d, paid) -> d to d.leftOver(paid) }.filter { it.second > 0 }

    /** What the customer of [doc] has coming from their other invoices. */
    fun creditFor(doc: Document): Long = if (doc.partyId == null) 0 else creditLeft(listOf(doc.companyId), doc.type).filter { it.first.partyId == doc.partyId && it.first.id != doc.id }.sumOf { it.second }

    /** Pays [amount] of [doc] with the customer's credit, the oldest first. */
    fun useCredit(doc: Document, amount: Long) = store.tx {
        val open = doc.stillOpen(paidCents(doc))
        if (doc.partyId == null) throw BookException("Pick a customer first.")
        if (amount <= 0) throw BookException("Enter how much of the credit to use.")
        if (amount > open) throw BookException("That is more than is still open on ${doc.number}.")
        var left = amount
        creditLeft(listOf(doc.companyId), doc.type).filter { it.first.partyId == doc.partyId && it.first.id != doc.id }.forEach { (source, has) ->
            val part = minOf(left, has)
            if (part > 0) {
                store.save(Tables.credit.new(doc.companyId) { date = today(); partyId = doc.partyId; fromDocumentId = source.id; toDocumentId = doc.id; amountCents = part })
                left -= part
                refreshStatus(source.id)
            }
        }
        if (left > 0) throw BookException("There isn't that much credit left.")
        refreshStatus(doc.id)
    }

    fun deleteCredit(c: Credit) = store.tx { store.delete(c); refreshStatus(c.fromDocumentId); refreshStatus(c.toDocumentId) }

    /** Paying back what was paid too much, or what a credit note comes to. */
    fun refund(doc: Document): Txn = newPayment(doc).apply {
        type = if (doc.type == DocType.BILL) TxnType.INCOME else TxnType.EXPENSE
        amountCents = doc.leftOver(paidCents(doc))
        memo = "Refund ${doc.number}"
    }

    private fun paymentStatus(doc: Document): String {
        if (doc.status == "cancelled") return doc.status
        val paid = paidCents(doc)
        val unpaid = if (doc.type == DocType.BILL) "open" else if (doc.status == "draft") "draft" else "sent"
        return when {
            // A credit note is settled once all of it was paid back or used.
            doc.totalCents < 0 -> if (doc.status == "draft" && paid == 0L) "draft" else if (paid <= doc.totalCents) "paid" else if (paid < 0) "partial" else if (doc.type == DocType.BILL) "open" else "sent"
            paid <= 0 -> if (doc.totalCents == 0L && doc.status == "paid") "paid" else unpaid
            paid >= doc.totalCents -> "paid"
            else -> "partial"
        }
    }

    /** Saves a payment and marks the document paid once they add up to its total. */
    fun savePayment(doc: Document, payment: Txn) = store.tx {
        payment.documentId = doc.id
        payment.partyId = doc.partyId
        store.save(payment)
        refreshStatus(doc.id)
    }

    fun newPayment(doc: Document): Txn = Tables.txn.new(doc.companyId) {
        type = if (doc.type == DocType.BILL) TxnType.EXPENSE else TxnType.INCOME
        date = today()
        amountCents = doc.stillOpen(paidCents(doc))
        accountId = store.get(Tables.company, doc.companyId)?.moneyAccountId
        memo = "${DocKind.of(doc.type).label} ${doc.number}"
        projectId = doc.projectId
        documentId = doc.id
    }

    fun refreshStatus(documentId: String?) {
        val doc = store.get(Tables.document, documentId) ?: return
        if (doc.deletedAt != null || !DocKind.of(doc.type).hasPayments) return
        val s = paymentStatus(doc)
        if (s != doc.status) { doc.status = s; store.save(doc) }
    }

    /** Deletes a transaction and, if it paid something, puts that back to unpaid. */
    fun deleteTxn(t: Txn) = store.tx {
        store.list(Tables.txnSplit, "txn_id = ?", listOf(t.id)).forEach { store.delete(it) }
        store.delete(t)
        refreshStatus(t.documentId)
    }

    /** Why [doc] can't be deleted, or null. */
    fun deleteProblem(doc: Document): String? = when {
        credits(doc.id).isNotEmpty() -> "Credit was used on or from ${doc.number}. Take that off first."
        DocKind.of(doc.type).hasPayments && store.list(Tables.document, "source_id = ? AND type = ?", listOf(doc.id, doc.type)).isNotEmpty() -> "${doc.number} has a credit note. Delete that first."
        payments(doc.id).isNotEmpty() -> "${doc.number} has payments. Delete those first."
        doc.type == DocType.WORK_ORDER && store.list(Tables.timeEntry, "work_order_id = ? AND invoice_id IS NOT NULL", listOf(doc.id)).isNotEmpty() ->
            "${doc.number} has been invoiced. Delete the invoice first."
        doc.type == DocType.WORK_ORDER && store.list(Tables.timeEntry, "work_order_id = ?", listOf(doc.id)).isNotEmpty() ->
            "${doc.number} has time on it. Move that time to another work order or delete it first."
        store.list(Tables.line, "source_line_id IN (SELECT id FROM line WHERE document_id = ? AND deleted_at IS NULL) AND document_id IN (SELECT id FROM document WHERE deleted_at IS NULL AND type != 'work_order' AND type != 'quote')", listOf(doc.id)).isNotEmpty() ->
            "Something was made from ${doc.number}. Delete that first."
        else -> null
    }

    /** Deletes a document and its lines. Time and purchases on a deleted invoice can be invoiced again. */
    fun delete(doc: Document) = store.tx {
        deleteProblem(doc)?.let { error(it) }
        val lines = lines(doc.id)
        lines.forEach { store.delete(it) }
        tasks(doc.id).forEach { store.delete(it) }
        store.delete(doc)
        if (doc.type == DocType.INVOICE) {
            store.list(Tables.timeEntry, "invoice_id = ?", listOf(doc.id)).forEach { it.invoiceId = null; it.invoiceLineId = null; it.lockedCents = null; store.save(it) }
            reopen(doc, lines)
        }
        refreshSources(lines.mapNotNull { it.sourceLineId }.toSet())
    }

    private fun reopen(invoice: Document, lines: List<Line>) {
        val orders = lines.mapNotNull { l -> store.get(Tables.line, l.sourceLineId)?.documentId } + listOfNotNull(invoice.sourceId)
        orders.toSet().mapNotNull { store.get(Tables.document, it) }.filter { it.type == DocType.WORK_ORDER && it.status == "invoiced" && it.deletedAt == null }
            .forEach { it.status = "done"; store.save(it) }
    }
}
