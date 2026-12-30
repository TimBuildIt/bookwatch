package com.bookwatch.shared.domain

import com.bookwatch.shared.schema.Asset
import com.bookwatch.shared.schema.AssetEvent
import com.bookwatch.shared.schema.Attachment
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.EventKind
import com.bookwatch.shared.schema.Receipt
import com.bookwatch.shared.schema.ServicePlan
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.schema.TxnSplit
import com.bookwatch.shared.schema.TxnType
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.schema.ColType.Number
import com.bookwatch.shared.schema.ColType.Text
import com.bookwatch.shared.money.roundDiv

/** Money, receipts, stock and assets. */
class Books(private val store: Store, private val documents: Documents, private val today: () -> String) {

    // ---- Balances and stock

    private fun sums(sql: String): Map<String, Long> =
        store.rows("SELECT k, SUM(n) FROM ($sql) AS s GROUP BY k", emptyList(), listOf(Text, Number)).associate { it[0] as String to it[1] as Long }

    private fun carry(company: String, kind: String): Map<String, Long> =
        store.rows("SELECT key, amount FROM _carry WHERE company_id = ? AND kind = ?", listOf(company, kind), listOf(Text, Number)).associate { it[0] as String to it[1] as Long }

    /** What is in each account now, by account id. Credit cards and loans are below zero when money is owed. */
    fun balances(company: String): Map<String, Long> {
        val moved = sums(Ledger.balances(company))
        val old = carry(company, "balance")
        return store.of(Tables.moneyAccount, listOf(company)).associate { it.id to it.openingCents + (moved[it.id] ?: 0) + (old[it.id] ?: 0) }
    }

    /** Quantity on hand by item id, thousandths. */
    fun stock(company: String): Map<String, Long> {
        val now = sums(Ledger.stock(company))
        val old = carry(company, "stock")
        return (now.keys + old.keys).associateWith { (now[it] ?: 0) + (old[it] ?: 0) }
    }

    // ---- Transactions

    fun splits(txnId: String): List<TxnSplit> = store.list(Tables.txnSplit, "txn_id = ?", listOf(txnId), "position")

    fun problem(t: Txn, splits: List<TxnSplit>): String? = when {
        !isIsoDate(t.date) -> "Pick a date."
        t.type == TxnType.TRANSFER && (t.accountId == null || t.toAccountId == null) -> "Pick both accounts."
        t.type == TxnType.TRANSFER && t.accountId == t.toAccountId -> "Pick two different accounts."
        t.amountCents == 0L -> "Enter an amount."
        splits.isNotEmpty() && splits.sumOf { it.amountCents } != t.amountCents -> "The splits don't add up to the total."
        else -> null
    }

    fun save(t: Txn, splits: List<TxnSplit>) = store.tx {
        problem(t, splits)?.let { throw BookException(it) }
        val keep = splits.map { it.id }.toSet()
        this.splits(t.id).filter { it.id !in keep }.forEach { store.delete(it) }
        splits.forEachIndexed { i, s -> s.txnId = t.id; s.position = i.toLong(); store.save(s) }
        store.save(t)
        documents.refreshStatus(t.documentId)
        // The cost shown on the vehicle follows the money.
        store.list(Tables.assetEvent, "txn_id = ?", listOf(t.id)).forEach { if (it.costCents != t.amountCents) { it.costCents = t.amountCents; store.save(it) } }
    }

    fun delete(t: Txn) = store.tx {
        store.list(Tables.assetEvent, "txn_id = ?", listOf(t.id)).forEach { it.txnId = null; it.costCents = 0; store.save(it) }
        store.list(Tables.receipt, "txn_id = ?", listOf(t.id)).forEach { it.txnId = null; it.status = "review"; store.save(it) }
        documents.deleteTxn(t)
    }

    // ---- Receipts

    /** A receipt waiting for approval, filled in from what could be read and from what this supplier usually is. */
    fun suggest(company: String, text: String, source: String, fileHash: String, id: String = com.bookwatch.shared.schema.newId()): Receipt = Tables.receipt.new(company, id) {
        this.source = source
        this.fileHash = fileHash
        receipts(company).fill(this, text)
    }

    /** Reads a waiting receipt again from its text, with what the program has learned since. Nothing is saved. */
    fun readAgain(r: Receipt): Receipt = r.apply { receipts(companyId).fill(this, rawText) }

    /** The person says which way the money went: the name, category, account and invoice follow. Nothing is saved. */
    fun turn(r: Receipt, direction: String): Receipt = r.apply { receipts(companyId).turn(this, direction) }

    private fun receipts(id: String) = Receipts(object : ReceiptFacts {
        private val of = listOf(id)
        override val company = store.get(Tables.company, id)
        override val people = store.of(Tables.member, of).map { it.name }
        override val parties = store.of(Tables.party, of)
        override val items by lazy { store.of(Tables.item, of) }
        override val vendors by lazy { store.of(Tables.itemVendor, of) }
        override fun lastTxn(partyId: String, type: String) = store.of(Tables.txn, of, "party_id = ? AND type = ?", listOf(partyId, type), "date DESC LIMIT 1").firstOrNull()
        override fun open(type: String) = store.of(Tables.document, of, "type = ? AND status IN ('sent', 'partial', 'open')", listOf(type)).map { it to it.stillOpen(documents.paidCents(it)) }.filter { it.second > 0 }
    }, today())

    fun problem(r: Receipt): String? = when {
        r.direction != TxnType.INCOME && r.direction != TxnType.EXPENSE -> "Say whether this money came in or went out."
        r.date == null || !isIsoDate(r.date!!) -> "Pick a date."
        r.totalCents == 0L -> "Enter the total."
        r.partyId == null && r.vendorName.isBlank() && r.documentId == null -> if (r.direction == TxnType.INCOME) "Enter who paid." else "Enter who was paid."
        else -> null
    }

    /**
     * Puts a receipt or check into the books as money out or in, with its picture linked to it. Everything listed on it
     * becomes a split with its part number, purchase order and vehicle; lines matched to an item also change the stock and
     * teach that supplier's price. What the list doesn't explain, such as tax, is a split of its own.
     */
    fun approve(r: Receipt): Txn = store.tx {
        problem(r)?.let { throw BookException(it) }
        store.get(Tables.receipt, r.id)?.let { if (it.status == "approved") throw BookException("This receipt has already been approved.") }
        val income = r.direction == TxnType.INCOME
        val pays = store.get(Tables.document, r.documentId)?.takeIf { it.deletedAt == null && it.type == if (income) DocType.INVOICE else DocType.BILL }
        val party = store.get(Tables.party, pays?.partyId ?: r.partyId) ?: store.of(Tables.party, listOf(r.companyId), "LOWER(name) = LOWER(?)", listOf(r.vendorName.trim())).firstOrNull()
            ?: Tables.party.new(r.companyId) { name = r.vendorName.trim(); if (!income) categoryId = r.categoryId }.also { store.save(it) }
        val lines = if (pays != null) emptyList() else ReceiptParser.decode(r.lines).filter { it.amountCents != 0L }
        val txn = Tables.txn.new(r.companyId) {
            type = r.direction
            date = r.date!!
            accountId = r.accountId
            partyId = party.id
            amountCents = r.totalCents
            taxCents = r.taxCents
            categoryId = if (pays == null) r.categoryId else null
            projectId = r.projectId ?: pays?.projectId
            workOrderId = r.workOrderId
            taskId = r.taskId
            assetId = r.assetId
            billable = r.workOrderId != null && !income && pays == null
            memo = r.memo.ifBlank { pays?.let { "${DocKind.of(it.type).label} ${it.number}" }.orEmpty() }
            documentId = pays?.id
            if (r.kind == ReceiptKind.CHECK) method = "Check"
            checkNumber = r.checkNumber
            theirNumber = r.theirNumber
            poNumber = r.poNumber
        }
        val splits = lines.map { l ->
            Tables.txnSplit.new(r.companyId) {
                description = l.description; itemId = l.itemId; amountCents = l.amountCents; partNumber = l.partNumber; poNumber = l.poNumber
                // Bought things come in; sold and returned ones go out.
                qty = kotlin.math.abs(l.qty) * if (l.itemId != null && income != l.amountCents < 0) -1 else 1
                categoryId = l.categoryId ?: r.categoryId; projectId = l.projectId ?: r.projectId; assetId = l.assetId ?: r.assetId
            }
        }.toMutableList()
        val rest = r.totalCents - splits.sumOf { it.amountCents }
        if (splits.isNotEmpty() && rest != 0L) splits += Tables.txnSplit.new(r.companyId) {
            description = if (rest == r.taxCents) "Sales tax" else "Everything else, with tax"; amountCents = rest; categoryId = r.categoryId; projectId = r.projectId; assetId = r.assetId
        }
        save(txn, splits)
        if (!income) lines.forEach { l -> if (l.itemId != null && l.qty > 0 && l.amountCents > 0) learnPrice(r.companyId, l.itemId, party.id, l.partNumber, roundDiv(l.amountCents * 100 * 1000, l.qty), r.date!!) }
        store.list(Tables.attachment, "owner_id = ?", listOf(r.id)).forEach { move(it, "txn", txn.id, r.projectId) }
        r.status = "approved"
        r.txnId = txn.id
        r.partyId = party.id
        store.save(r)
        txn
    }

    /** Remembers what a supplier charges and calls an item, and makes it the item's cost. */
    fun learnPrice(company: String, itemId: String, partyId: String, partNumber: String, price: Long, on: String) {
        val v = store.of(Tables.itemVendor, listOf(company), "item_id = ? AND party_id = ?", listOf(itemId, partyId)).firstOrNull()
            ?: Tables.itemVendor.new(company) { this.itemId = itemId; this.partyId = partyId }
        if (v.lastOn != null && v.lastOn!! > on) return
        v.price = price
        v.lastOn = on
        if (partNumber.isNotEmpty()) v.partNumber = partNumber
        store.save(v)
        store.get(Tables.item, itemId)?.let { if (it.costPrice != price) { it.costPrice = price; store.save(it) } }
    }

    private fun move(a: Attachment, table: String, id: String, project: String?) {
        a.ownerTable = table
        a.ownerId = id
        a.projectId = project ?: a.projectId
        store.save(a)
    }

    /** Switches what new things are measured in. The price per mile is converted; records stay as they are. */
    fun setUnits(companyId: String, to: Units) = store.tx {
        val c = store.get(Tables.company, companyId) ?: throw BookException("This company isn't here any more.")
        c.mileagePrice = Units.price(c.mileagePrice, Units.of(c).distance, to.distance)
        c.units = to.key
        store.save(c)
    }

    // ---- Vehicles, tools, buildings

    /** Saves something that happened to an asset and, when it cost money, the expense that goes with it. */
    fun saveEvent(e: AssetEvent, accountId: String?, recordMoney: Boolean) = store.tx {
        val asset = store.get(Tables.asset, e.assetId) ?: throw BookException("This asset doesn't exist any more.")
        val old = store.get(Tables.txn, e.txnId)?.takeIf { it.deletedAt == null }
        if (recordMoney && e.costCents > 0) {
            val t = old ?: Tables.txn.new(e.companyId) { categoryId = categoryFor(e) }
            t.type = TxnType.EXPENSE
            t.date = e.date
            t.amountCents = e.costCents
            t.partyId = e.partyId
            t.accountId = accountId
            t.assetId = e.assetId
            t.memo = listOf(asset.name, eventLabel(e.kind), e.description).filter { it.isNotBlank() }.joinToString(" · ")
            store.save(t)
            e.txnId = t.id
        } else if (old != null && recordMoney) {
            documents.deleteTxn(old)
            e.txnId = null
        }
        store.save(e)
        store.get(Tables.servicePlan, e.planId)?.let { p ->
            if (p.lastOn == null || e.date >= p.lastOn!!) { p.lastOn = e.date; p.lastMeter = e.meter ?: p.lastMeter; store.save(p) }
        }
    }

    fun deleteEvent(e: AssetEvent) = store.tx {
        store.get(Tables.txn, e.txnId)?.takeIf { it.deletedAt == null }?.let { documents.deleteTxn(it) }
        store.delete(e)
    }

    private fun categoryFor(e: AssetEvent): String? {
        val words = when (e.kind) {
            EventKind.FUEL -> listOf("fuel", "vehicle")
            EventKind.INSURANCE -> listOf("insurance")
            EventKind.TAX -> listOf("property tax", "taxes")
            EventKind.REGISTRATION, EventKind.INSPECTION -> listOf("licenses", "vehicle")
            else -> listOf("repairs", "vehicle")
        }
        val all = store.of(Tables.category, listOf(e.companyId), "income = 0")
        return words.firstNotNullOfOrNull { w -> all.firstOrNull { it.name.contains(w, ignoreCase = true) } }?.id
    }

    fun events(assetId: String): List<AssetEvent> = store.list(Tables.assetEvent, "asset_id = ?", listOf(assetId), "date DESC, meter DESC")
    val vehicles = Vehicles(store)

    companion object {
        fun eventLabel(kind: String) = when (kind) {
            EventKind.TAX -> "Property tax"
            else -> kind.replaceFirstChar { it.uppercase() }
        }

        /**
         * Miles per gallon or liters per 100 km (hours per gallon or liters an hour), in tenths, for each full tank:
         * the way since the last full tank against all the fuel put in since then. Fill-ups that weren't full count
         * toward the next full one. Key: event id. [economyUnit] says what the numbers are.
         */
        fun economy(events: List<AssetEvent>, meterUnit: String, units: Units): Map<String, Long> {
            fun tenths(way: Long, fuel: Long): Long {
                val d = Units.distance(way, meterUnit, units.distance)
                return if (units == Units.Imperial) roundDiv(d * 1000, fuel) else if (d == 0L) 0 else if (meterUnit == "hr") roundDiv(fuel, d * 10) else roundDiv(fuel * 10, d)
            }
            val out = LinkedHashMap<String, Long>()
            var lastFull: Long? = null
            var fuel = 0L
            events.filter { it.kind == EventKind.FUEL && it.meter != null && it.qty > 0 }.sortedBy { it.meter }.forEach { e ->
                fuel += Units.fuel(e.qty, e.fuelUnit, units.fuel)
                if (e.fullTank) {
                    lastFull?.let { start -> if (e.meter!! > start) out[e.id] = tenths(e.meter!! - start, fuel) }
                    lastFull = e.meter
                    fuel = 0
                }
            }
            return out
        }

        fun economyUnit(meterUnit: String, units: Units) = when {
            meterUnit == "hr" -> if (units == Units.Metric) "L/hr" else "hr/gal"
            units == Units.Metric -> "L/100 km"
            else -> "mpg"
        }
    }
}

/** Something that needs attention. [table] and [id] say what to open. */
data class Reminder(val title: String, val detail: String, val dueOn: String?, val table: String, val id: String, val companyId: String, val overdue: Boolean)

class Reminders(private val store: Store, private val books: Books, private val documents: Documents, private val today: () -> String) {
    fun all(companies: List<String>, daysAhead: Int = 30): List<Reminder> = companies.flatMap { due(it, daysAhead) }.sortedWith(compareBy({ it.dueOn ?: "0" }, { it.title }))

    private fun due(company: String, ahead: Int): List<Reminder> {
        val now = today()
        val until = addDays(now, ahead)
        val out = ArrayList<Reminder>()
        fun day(d: String) = daysBetween(now, d).let { n -> if (n < 0) "${-n} days late" else if (n == 0) "today" else if (n == 1) "tomorrow" else "in $n days" }

        store.of(Tables.document, listOf(company), "type IN ('invoice', 'bill') AND status IN ('sent', 'partial', 'open') AND total_cents >= 0 AND due_on IS NOT NULL AND due_on <= ?", listOf(until)).forEach { d ->
            // Money owed to us only matters once it's late; money we owe matters before.
            if (d.type == "invoice" && d.dueOn!! >= now) return@forEach
            val who = store.get(Tables.party, d.partyId)?.name ?: "No name"
            out += Reminder(if (d.type == "invoice") "$who hasn't paid ${d.number}" else "Pay ${d.theirNumber.ifBlank { d.number }} to $who", day(d.dueOn!!), d.dueOn, "document", d.id, company, d.dueOn!! < now)
        }
        val assets = store.of(Tables.asset, listOf(company), "archived = 0")
        assets.forEach { found ->
            // Whose it is matters: these are the ones to call a customer about.
            val a = found.apply { store.get(Tables.party, partyId)?.let { name = "$name (${it.name})" } }
            val events = books.events(a.id)
            events.filter { it.expiresOn != null }.groupBy { it.kind }.forEach { (kind, list) ->
                val last = list.maxBy { it.expiresOn!! }
                if (last.expiresOn!! <= until) out += Reminder("${a.name}: ${Books.eventLabel(kind).lowercase()}", day(last.expiresOn!!), last.expiresOn, "asset", a.id, company, last.expiresOn!! < now)
            }
            store.list(Tables.servicePlan, "asset_id = ?", listOf(a.id)).forEach { p -> service(a, p, events, now, until)?.let { out += it } }
        }
        val stock = books.stock(company)
        store.of(Tables.item, listOf(company), "archived = 0 AND track_stock = 1 AND min_qty > 0").forEach { i ->
            if ((stock[i.id] ?: 0) < i.minQty) out += Reminder("${i.name} is running low", "${com.bookwatch.shared.money.formatQty(stock[i.id] ?: 0)} ${i.unit} left", null, "item", i.id, company, false)
        }
        return out
    }

    private fun service(a: Asset, p: ServicePlan, events: List<AssetEvent>, now: String, until: String): Reminder? {
        val (dueOn, dueMeter) = nextService(p)
        val meter = books.vehicles.meter(a, events)
        // A tenth of the interval ahead counts as soon.
        val byMeter = dueMeter != null && meter != null && meter >= dueMeter - p.everyMeter / 10
        val byDate = dueOn != null && dueOn <= until
        if (!byMeter && !byDate) return null
        val left = if (dueMeter != null && meter != null) (dueMeter - meter) / 10 else null
        val detail = listOfNotNull(
            left?.let { if (it < 0) "${-it} ${a.meterUnit} over" else "$it ${a.meterUnit} to go" },
            dueOn?.let { "due ${shortDay(it)}" },
        ).joinToString(", ")
        return Reminder("${a.name}: ${p.name}", detail, dueOn, "asset", a.id, a.companyId, dueOn != null && dueOn < now || left != null && left < 0)
    }

    companion object {
        /** When a service is due next: a day, a meter reading, or both. */
        fun nextService(p: ServicePlan): Pair<String?, Long?> = Pair(
            if (p.everyMonths > 0 && p.lastOn != null) addMonths(p.lastOn!!, p.everyMonths.toInt()) else null,
            if (p.everyMeter > 0) (p.lastMeter ?: 0) + p.everyMeter else null,
        )
    }
}
