package com.bookwatch.app.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import com.bookwatch.shared.money.formatQty
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.domain.label
import com.bookwatch.shared.domain.ReceiptKind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bookwatch.app.Core
import com.bookwatch.app.ui.kit.*
import com.bookwatch.app.ui.kit.Number
import com.bookwatch.app.ui.kit.Text
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.*
import com.bookwatch.shared.money.*
import com.bookwatch.shared.schema.*
import com.bookwatch.shared.store.link
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

fun newTxn(nav: Nav, type: String) = nav.forCompany(Area.Money) { c -> nav.open { TxnPage(null, c, type) } }

@Composable
fun MoneyTab(rights: Rights) = TabbedPages(listOf("Transactions", "Receipts", "Accounts", "Categories")) {
    when (it) { 0 -> TxnList(rights); 1 -> ReceiptList(rights); 2 -> AccountList(rights); else -> CategoryList(rights) }
}

fun signed(t: Txn) = if (t.type == TxnType.INCOME) t.amountCents else -t.amountCents
/** Always green, also when the theme is red for Christmas. */
val moneyIn @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color(0xFF2E7D32) else Color(0xFF66BB6A)
private val KINDS = mapOf(TxnType.INCOME to "Income", TxnType.EXPENSE to "Expense", TxnType.TRANSFER to "Transfer")

@Composable
private fun TxnList(rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current
    class Row(val t: Txn, val party: String?, val category: String?, val account: String?, val to: String?)
    val rows by load("txn", "party", "category", "money_account") { c ->
        val p = c.store.of(Tables.party, c.companies()).associate { it.id to it.name }; val g = c.store.of(Tables.category, c.companies()).associate { it.id to it.name }; val a = c.store.of(Tables.moneyAccount, c.companies()).associate { it.id to it.name }
        c.store.of(Tables.txn, c.companies()).map { Row(it, p[it.partyId], g[it.categoryId], a[it.accountId], a[it.toAccountId]) }
    }
    val balances by load("txn", "money_account", "_link") { c -> c.companies().flatMap { id -> val b = c.books.balances(id); c.store.of(Tables.moneyAccount, listOf(id), "archived = 0").map { it to (b[it.id] ?: 0) } } }
    var adding by remember { mutableStateOf(false) }
    ListPage(
        rows, "txns", "transactions", { it.t.id }, { listOf(it.party, it.t.memo, it.category, it.account, it.to, it.t.checkNumber, co.cash(it.t.companyId, it.t.amountCents)) },
        listOf(SortBy("Date", true, { day(it.t.date) }) { it.t.date }, SortBy("Amount", true, { co.cash(it.t.companyId, it.t.amountCents) }) { it.t.amountCents }, SortBy("Name", false, { it.party }) { it.party?.lowercase() ?: "~" }),
        company = { it.t.companyId }, date = { it.t.date },
        filters = listOf(FilterBy("Kind", false) { PickerOption(it.t.type, KINDS[it.t.type]!!) }, FilterBy("Account") { r -> r.t.accountId?.let { PickerOption(it, r.account ?: "?") } }, FilterBy("Category") { r -> r.t.categoryId?.let { PickerOption(it, r.category ?: "?") } }, FilterBy("From / to") { r -> r.t.partyId?.let { PickerOption(it, r.party ?: "?") } }),
        onAdd = if (rights.edit(Area.Money)) ({ adding = true }) else null,
        onDelete = if (rights.edit(Area.Money)) ({ l -> core.act { core.store.tx { l.forEach { core.books.delete(it.t) } } } }) else null,
        empty = "Nothing yet. Add income, an expense or a transfer with +.",
        header = { shown, _ ->
            item("balances") { Tiles(*balances.orEmpty().map { (a, b) -> Tile(co.cash(a.companyId, b), co.with(a.companyId, a.name), b < 0 && a.kind != "card" && a.kind != "loan") }.toTypedArray(), modifier = Modifier.padding(12.dp)) }
            if (shown.size > 1) item("sum") { Note("${shown.size} · in ${co.cash(shown.filter { it.t.type == TxnType.INCOME }.sumOf { it.t.amountCents })} · out ${co.cash(shown.filter { it.t.type == TxnType.EXPENSE }.sumOf { it.t.amountCents })}", Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        },
        onOpen = { nav.open { TxnPage(it.t, it.t.companyId, it.t.type) } },
    ) { r ->
        val t = r.t; val income = signed(t) > 0
        ListRow(
            if (t.type == TxnType.TRANSFER) "${r.account ?: "?"} → ${r.to ?: "?"}" else r.party ?: t.memo.ifBlank { r.category ?: KINDS[t.type]!! }, co.with(t.companyId, t.memo.takeIf { r.party != null }, r.category),
            (if (t.type == TxnType.TRANSFER) "" else if (income) "+" else "−") + co.cash(t.companyId, kotlin.math.abs(t.amountCents)), listOfNotNull(day(t.date), r.account.takeIf { t.type != TxnType.TRANSFER }).joinToString(" · "),
            when (t.type) { TxnType.TRANSFER -> MaterialTheme.colorScheme.outline; TxnType.INCOME -> moneyIn; else -> MaterialTheme.colorScheme.tertiary }, if (t.type == TxnType.INCOME) moneyIn else Color.Unspecified,
        )
    }
    if (adding) AlertDialog({ adding = false }, { TextButton({ adding = false }) { Text("Cancel") } }, title = { Text("Add") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BigButton("Income", MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth()) { adding = false; newTxn(nav, TxnType.INCOME) }
            BigButton("Expense", MaterialTheme.colorScheme.tertiary, Modifier.fillMaxWidth()) { adding = false; newTxn(nav, TxnType.EXPENSE) }
            BigButton("Transfer between accounts", MaterialTheme.colorScheme.secondary, Modifier.fillMaxWidth()) { adding = false; newTxn(nav, TxnType.TRANSFER) }
        }
    })
}

/** Income, an expense or a transfer. [row] is one from the books, or a filled-in new one when [fresh]. */
@Composable
fun TxnPage(row: Txn?, company: String, type: String, fresh: Boolean = row == null, fill: (Txn) -> Unit = {}) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val form = rememberForm()
    val k = rememberChoices(company)
    val loaded = once(row?.id) { c ->
        // Read again rather than trusted from the list it was opened from.
        val t = (if (fresh) row else c.store.get(Tables.txn, row!!.id)) ?: Tables.txn.new(company) {
            this.type = type; date = todayIso()
            val open = c.store.of(Tables.moneyAccount, listOf(company), "archived = 0")
            accountId = c.store.get(Tables.company, company)?.moneyAccountId ?: open.singleOrNull()?.id
            fill(this)
        }
        t to (if (fresh) emptyList() else c.books.splits(t.id))
    }
    val rules = once(company) { it.store.link(company)?.accessRules() }
    if (k == null || loaded == null || rules == null) return Loading()
    val t = loaded.first; val splits = remember { mutableStateListOf<TxnSplit>().apply { addAll(loaded.second) } }
    val edit = rules.edit(Area.Money); val income = t.type == TxnType.INCOME; val transfer = t.type == TxnType.TRANSFER
    val doc = once(t.documentId) { c -> c.store.get(Tables.document, t.documentId)?.let { DocKind.of(it.type).label + " " + it.number } ?: "" }
    form.changes
    val left = t.amountCents - splits.sumOf { it.amountCents }
    FormPage(
        if (doc.isNullOrEmpty()) KINDS[t.type]!! else "Payment · $doc", form, ready = core.books.problem(t, splits) == null,
        onSave = if (edit) ({ core.act({ nav.back() }) { core.books.save(t, splits) } }) else null,
        onDelete = if (fresh || !edit) null else ({ core.act({ nav.back() }) { core.books.delete(t) } }), deleteText = "It's removed from the books on every device. A receipt it came from goes back to the list to approve.",
    ) {
        Side { form.Money("Amount", t::amountCents, Modifier.weight(1f), minus = true); form.On("Date", t::date, Modifier.weight(1f)) }
        if (transfer) {
            form.Pick("From", k.accounts, t::accountId, none = null, was = k.was(Tables.moneyAccount, t.accountId)); form.Pick("To", k.accounts, t::toAccountId, none = null, was = k.was(Tables.moneyAccount, t.toAccountId))
            form.Text("Memo", t::memo)
        } else {
            form.Pick(if (income) "From" else "Paid to", k.anyone, t::partyId, was = k.was(Tables.party, t.partyId), onAdd = if (rules.edit(Area.Contacts)) ({ t.partyId = k.addParty(it) }) else null, onChange = { p ->
                if (t.categoryId == null && !income) t.categoryId = k.parties.firstOrNull { it.id == p }?.categoryId
            })
            if (splits.isEmpty()) form.Pick("Category", k.categoryOptions(income), t::categoryId, was = k.was(Tables.category, t.categoryId), onAdd = { t.categoryId = k.addCategory(it, income) })
            form.Pick(if (income) "Into account" else "Paid from", k.accounts, t::accountId, was = k.was(Tables.moneyAccount, t.accountId))
            Side {
                form.Money("Sales tax in it", t::taxCents, Modifier.weight(1f))
                form.Choice("How", listOf("" to "—") + listOf("Check", "Cash", "Card", "Bank transfer", "Other").map { it to it }, t::method, Modifier.weight(1f))
            }
            if (t.method == "Check") form.Text("Check number", t::checkNumber, type = KeyboardType.Number)
            if (doc.isNullOrEmpty()) {
                form.Pick("Project", k.projects, t::projectId, was = k.was(Tables.project, t.projectId))
                if (!income) {
                    form.Pick("Work order", k.orderOptions, t::workOrderId, was = k.was(Tables.document, t.workOrderId), onChange = { o -> k.orders.firstOrNull { it.id == o }?.let { t.projectId = it.projectId ?: t.projectId; t.billable = true } ?: run { t.billable = false } })
                    if (t.workOrderId != null) form.Check("Charge on to the customer", t::billable)
                }
                if (k.assets.isNotEmpty()) form.Pick("Vehicle or asset", k.assetOptions, t::assetId, was = k.was(Tables.asset, t.assetId))
            }
            Side { form.Text("PO number", t::poNumber, Modifier.weight(1f)); form.Text("Their number", t::theirNumber, Modifier.weight(1f)) }
            form.Text("Memo", t::memo)
            Section(if (splits.isEmpty()) "" else "Split", action = {}) {
                splits.forEach { s ->
                    key(s.id) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Side { form.Pick("Category", k.categoryOptions(income), s::categoryId, Modifier.weight(1f), was = k.was(Tables.category, s.categoryId)); form.Money("Amount", s::amountCents, Modifier.weight(1f), minus = true) }
                                form.Text("What", s::description)
                                Side { form.Text("Part number", s::partNumber, Modifier.weight(1f)); form.Text("PO number", s::poNumber, Modifier.weight(1f)) }
                                Side { if (k.assets.isNotEmpty()) form.Pick("Vehicle", k.assetOptions, s::assetId, Modifier.weight(1f), was = k.was(Tables.asset, s.assetId)); form.Pick("Project", k.projects, s::projectId, Modifier.weight(1f), was = k.was(Tables.project, s.projectId)) }
                                if (k.items.isNotEmpty() && !income) Side { form.Pick("Into stock", k.itemOptions, s::itemId, Modifier.weight(1f), none = "Not stocked", was = k.was(Tables.item, s.itemId)); if (s.itemId != null) form.Number("Quantity", 3, s::qty, Modifier.weight(1f)) }
                            }
                            IconButton({ splits.remove(s); form.touched() }) { Icon(Icons.Filled.Close, "Remove") }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    }
                }
                if (splits.isNotEmpty()) Note(if (left == 0L) "Adds up." else "${co.cash(company, left)} left to split", error = left != 0L)
                if (edit) TextButton({ splits += Tables.txnSplit.new(company) { amountCents = left; categoryId = if (splits.isEmpty()) t.categoryId else null; projectId = t.projectId }; form.touched() }) { Text(if (splits.isEmpty()) "Split over categories" else "Add to split") }
            }
        }
        if (!fresh) FilesSection("txn", t.id, company, t.projectId, edit)
    }
}

// ---- Receipts

/** Reads [uris] as receipts, wherever they came from. */
fun takeReceipts(core: Core, nav: Nav, uris: List<Uri>, source: String) = nav.forCompany(Area.Purchasing, own = true) { c ->
    core.say(if (uris.size == 1) "Reading the receipt…" else "Reading ${uris.size} receipts…")
    core.act({ made: List<Receipt> ->
        if (made.isEmpty()) core.say(if (uris.size == 1) "This one was added before." else "These were all added before.")
        else if (made.size == 1 && core.can(c, Area.Purchasing) && core.can(c, Area.Money)) nav.open { ReceiptPage(made[0].id) } else core.say("${made.size} added to the list to approve.")
    }) { uris.mapNotNull { core.reader.receipt(core.reader.load(it), c, source) } }
}

@Composable
fun ReceiptsPage() = PlainPage("Receipts") { pad -> Box(Modifier.padding(pad)) { ReceiptList(rememberRights()) } }

private val PAPERS = mapOf(ReceiptKind.RECEIPT to "Receipt", ReceiptKind.INVOICE to "Invoice", ReceiptKind.CHECK to "Check")
private fun way(r: Receipt) = when (r.direction) { TxnType.INCOME -> "Money in"; TxnType.EXPENSE -> "Money out"; else -> "In or out?" }

@Composable
private fun ReceiptList(rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current
    val rows by load("receipt", "party") { c -> c.store.of(Tables.receipt, c.companies(), "status = 'review'").map { it to (c.store.get(Tables.party, it.partyId)?.name ?: it.vendorName.ifBlank { null }) } }
    val picker = rememberFilePicker { takeReceipts(core, nav, it, "phone") }
    // New files in the receipts folder are read when this list is opened, not in the background.
    LaunchedEffect(Unit) { if (core.settings.now.receiptFolder != null) core.act({ n: Int -> if (n > 0) core.say("$n new from the receipts folder.") }) { core.reader.scanFolder() } }
    ListPage(
        rows, "receipts", "receipts", { it.first.id }, { listOf(it.second, it.first.memo, it.first.checkNumber, it.first.theirNumber, it.first.rawText) },
        listOf(SortBy("Date", true, { day(it.first.date) }) { it.first.date ?: "" }, SortBy("Name", false, { it.second }) { it.second?.lowercase() ?: "~" }, SortBy("Title", false, { it.first.memo }) { it.first.memo.lowercase() }, SortBy("Amount", true, { co.cash(it.first.companyId, it.first.totalCents) }) { it.first.totalCents }),
        company = { it.first.companyId }, date = { it.first.date },
        filters = listOf(
            FilterBy("From / to") { r -> r.second?.let { PickerOption(it, it) } }, FilterBy("Kind", false) { r -> PickerOption(r.first.kind, PAPERS[r.first.kind] ?: "Receipt") },
            FilterBy("In or out", false) { r -> PickerOption(r.first.direction.ifEmpty { "?" }, way(r.first)) }, FilterBy("Source", false) { PickerOption(it.first.source, it.first.source.replaceFirstChar(Char::uppercase)) },
        ),
        onDelete = { l -> core.act { l.forEach { deleteReceipt(core, it.first) } } },
        empty = "Nothing to approve. Take a picture of a receipt, an invoice or a check, or share one to BookWatch from another app.",
        header = { _, _ -> if (rights.own(Area.Purchasing)) item("add") { Row(Modifier.padding(12.dp), Arrangement.spacedBy(8.dp)) { BigButton("Take a picture", MaterialTheme.colorScheme.primary, onClick = picker.camera); BigButton("Pick files", onClick = picker.pick) } } },
        onOpen = { nav.open { ReceiptPage(it.first.id) } },
    ) { (r, name) ->
        val from = name ?: "Couldn't read who it's from"; val income = r.direction == TxnType.INCOME; val known = r.direction.isNotEmpty()
        ListRow(
            r.memo.ifBlank { from }, co.with(r.companyId, from.takeIf { r.memo.isNotBlank() }, PAPERS[r.kind], way(r).takeIf { !known }),
            (if (!known) "" else if (income == r.totalCents >= 0) "+" else "−") + co.cash(r.companyId, kotlin.math.abs(r.totalCents)), if (r.date == null) "No date read" else day(r.date),
            if (!known) MaterialTheme.colorScheme.error else if (income) moneyIn else MaterialTheme.colorScheme.tertiary, if (income) moneyIn else Color.Unspecified,
        )
    }
}

private suspend fun deleteReceipt(core: Core, r: Receipt) = core.store.tx { core.store.list(Tables.attachment, "owner_id = ?", listOf(r.id)).forEach { core.store.delete(it) }; core.store.delete(r) }

/** A line of a receipt while it's being checked. */
private class Bought(l: ReceiptLine) {
    var description = l.description; var amountCents = l.amountCents; var qty = l.qty; var partNumber = l.partNumber; var itemId = l.itemId
    var categoryId = l.categoryId; var poNumber = l.poNumber; var assetId = l.assetId; var projectId = l.projectId
    fun line() = ReceiptLine(description, amountCents, qty, partNumber, itemId, categoryId, poNumber, assetId, projectId)
}

@Composable
fun ReceiptPage(id: String) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val form = rememberForm()
    val r = once(id) { it.store.get(Tables.receipt, id) } ?: return Loading()
    val c = r.companyId; val k = rememberChoices(c); val rules = once(c) { it.store.link(c)?.accessRules() }
    val pics by load("attachment", key = id) { it.store.list(Tables.attachment, "owner_id = ?", listOf(id)) }
    val open = once(c) { x -> listOf(DocType.INVOICE, DocType.BILL).flatMap { t -> x.store.of(Tables.document, listOf(c), "type = ? AND status IN ('sent', 'partial', 'open')", listOf(t), "date DESC") } }
    val lines = remember { mutableStateListOf<Bought>().apply { addAll(ReceiptParser.decode(r.lines).map(::Bought)) } }
    if (k == null || rules == null || open == null) return Loading()
    val approve = rules.edit(Area.Purchasing) && rules.edit(Area.Money)
    var text by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    form.changes
    fun store() { r.lines = ReceiptParser.encode(lines.map { it.line() }) }
    /** The books looked at it again: the form starts over with what they say now. */
    fun fresh() { lines.clear(); lines.addAll(ReceiptParser.decode(r.lines).map(::Bought)); again++; form.touched() }
    val income = r.direction == TxnType.INCOME; val check = r.kind == ReceiptKind.CHECK
    FormPage(
        PAPERS[r.kind] ?: "Receipt", form, saveLabel = "Approve", ready = core.books.problem(r) == null,
        onSave = if (approve) ({ store(); core.act({ _: Txn -> nav.back(); core.say("Added to the books.") }) { core.books.approve(r) } }) else null,
        onDelete = { core.act({ nav.back() }) { deleteReceipt(core, r) } }, deleteText = "It and its picture are removed.",
        actions = { TextButton({ store(); core.act({ nav.back() }) { core.store.save(r) } }) { Text("Later") } },
    ) {
        Row(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) { pics.orEmpty().forEach { a -> Thumb(a) { nav.open { Viewer(a, false) } } }; Note("Tap the picture to see it large. Check what was read, then approve it.") }
        if (r.direction.isEmpty()) Note("This check doesn't say clearly whether you got it or wrote it. Pick one:", error = true)
        Side {
            fun turn(to: String) { if (r.direction != to) { store(); core.act({ _: Receipt -> fresh() }) { core.books.turn(r, to) } } }
            BigButton("↓ Money in", if (income) moneyIn else MaterialTheme.colorScheme.outline, Modifier.weight(1f)) { turn(TxnType.INCOME) }
            BigButton("↑ Money out", if (r.direction == TxnType.EXPENSE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline, Modifier.weight(1f)) { turn(TxnType.EXPENSE) }
        }
        key(again) {
            form.Pick(if (income) "Who paid" else "Who was paid", if (income) k.customers else k.suppliers, r::partyId, none = if (r.vendorName.isBlank()) "None" else "New: ${r.vendorName}", was = k.was(Tables.party, r.partyId), onAdd = { r.partyId = k.addParty(it) }, onChange = { p ->
                if (!income) k.parties.firstOrNull { it.id == p }?.categoryId?.let { r.categoryId = it }
                if (r.documentId != null && open.firstOrNull { it.id == r.documentId }?.partyId != p) r.documentId = null
            })
            if (r.partyId == null) form.Text("Name on it", r::vendorName, caps = KeyboardCapitalization.Words)
            Side { form.Money("Total", r::totalCents, Modifier.weight(1f), minus = true); form.Day("Date", r::date, Modifier.weight(1f)) }
            Side {
                if (check) form.Text("Check number", r::checkNumber, Modifier.weight(1f), type = KeyboardType.Number) else form.Money("Sales tax in it", r::taxCents, Modifier.weight(1f), minus = true)
                form.Pick(if (income) "Into account" else "Paid from", k.accounts, r::accountId, Modifier.weight(1f), was = k.was(Tables.moneyAccount, r.accountId))
            }
            val bills = open.filter { it.type == (if (income) DocType.INVOICE else DocType.BILL) && (r.partyId == null || it.partyId == r.partyId) }
            if (bills.isNotEmpty() || r.documentId != null) form.Pick(if (income) "Pays our invoice" else "Pays their invoice", bills.map { PickerOption(it.id, "${it.label(k.name(it.partyId))} · ${co.cash(c, it.totalCents)}") }, r::documentId, was = k.was(Tables.document, r.documentId), onChange = { d -> open.firstOrNull { it.id == d }?.let { r.partyId = it.partyId } })
            form.Text("Title", r::memo)
            Side { form.Text("PO number", r::poNumber, Modifier.weight(1f)); form.Text("Their number", r::theirNumber, Modifier.weight(1f)) }
            if (r.documentId == null) {
                form.Pick("Category", k.categoryOptions(income), r::categoryId, was = k.was(Tables.category, r.categoryId), onAdd = { r.categoryId = k.addCategory(it, income) })
                if (!income) form.Pick("Work order", k.orderOptions, r::workOrderId, was = k.was(Tables.document, r.workOrderId), onChange = { o -> k.orders.firstOrNull { it.id == o }?.projectId?.let { r.projectId = it } })
                form.Pick("Project", k.projects, r::projectId, was = k.was(Tables.project, r.projectId))
                form.Pick("Vehicle or asset", k.assetOptions, r::assetId, was = k.was(Tables.asset, r.assetId), onAdd = if (rules.edit(Area.Assets)) ({ r.assetId = k.addAsset(it, null) }) else null)
                val listed = lines.sumOf { it.amountCents }; val rest = r.totalCents - listed
                Section(if (income) "What it was for" else "What was bought", action = {
                    if (approve) TextButton({ nav.open { BoughtPage(Bought(ReceiptLine("", (rest - r.taxCents).coerceAtLeast(0))), r, k, null) { lines += it; store(); form.touched() } } }) { Text("Add line") }
                }) {
                    lines.forEachIndexed { i, l ->
                        if (i > 0) HorizontalDivider()
                        val each = if (l.qty > 1000) "${formatQty(l.qty)} × ${co.cash(c, com.bookwatch.shared.money.roundDiv(l.amountCents * 1000, l.qty))}" else null
                        ListRow(l.description.ifBlank { "Line ${i + 1}" }, listOfNotNull(each, l.partNumber.takeIf { it.isNotBlank() }?.let { "Part $it" }, l.poNumber.takeIf { it.isNotBlank() }?.let { "PO $it" }, k.was(Tables.asset, l.assetId), k.was(Tables.item, l.itemId)?.let { "Inventory: $it" }).joinToString(" · "), co.cash(c, l.amountCents), modifier = Modifier.clickable(approve) {
                            nav.open { BoughtPage(Bought(l.line()), r, k, { lines.remove(l); store(); form.touched() }) { n -> lines[lines.indexOf(l)] = n; store(); form.touched() } }
                        })
                    }
                    if (lines.isEmpty()) Note("No items were read. The whole amount goes to the category above.") else {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        Line2("Listed", co.cash(c, listed)); if (rest != 0L) Line2(if (rest == r.taxCents) "Sales tax" else "Everything else, with tax", co.cash(c, rest)); Line2("Total", co.cash(c, r.totalCents), true)
                        if (approve) TextButton({ r.memo = ReceiptParser.summary(lines.map { it.description to it.amountCents }); form.touched() }) { Text("Make the title from these") }
                    }
                }
            }
        }
        TextButton({ text = !text }) { Text(if (text) "Hide the text on it" else "Show the text on it") }
        if (text) { Note(r.rawText.ifBlank { "Nothing could be read." }); if (approve && r.rawText.isNotBlank()) TextButton({ core.act({ _: Receipt -> fresh() }) { core.books.readAgain(r) } }) { Text("Read it again, replacing what you changed") } }
    }
}

@Composable
private fun BoughtPage(l: Bought, r: Receipt, k: Choices, onRemove: (() -> Unit)?, onDone: (Bought) -> Unit) {
    val nav = LocalNav.current; val form = rememberForm(); val income = r.direction == TxnType.INCOME
    form.changes
    FormPage(if (onRemove == null) "New line" else "Line", form, saveLabel = "Done", ready = l.description.isNotBlank(), onSave = { onDone(l); nav.back() }, onDelete = onRemove?.let { { it(); nav.back() } }, deleteText = "The line is taken off this list.") {
        form.Text("Description", l::description, lines = 2)
        Side { form.Text("Part number", l::partNumber, Modifier.weight(1f), caps = KeyboardCapitalization.Characters); form.Number("Quantity", 3, l::qty, Modifier.weight(1f)) }
        form.Money("Amount in total", l::amountCents, minus = true)
        form.Pick("Inventory item", k.itemOptions, l::itemId, none = "Not stocked", was = k.was(Tables.item, l.itemId), onAdd = if (mayAdd(r.companyId, Area.Inventory)) ({ name -> l.itemId = k.addItem(name, l.partNumber, if (l.qty > 0) com.bookwatch.shared.money.roundDiv(l.amountCents * 100_000, l.qty) else 0) }) else null)
        Note(if (income) "An item picked here is taken off the stock." else "An item picked here is added to the stock, and its price here is remembered.")
        form.Text("PO number", l::poNumber)
        form.Pick("Vehicle or asset", k.assetOptions, l::assetId, none = "Same as the rest", was = k.was(Tables.asset, l.assetId))
        form.Pick("Project", k.projects, l::projectId, none = "Same as the rest", was = k.was(Tables.project, l.projectId))
        form.Pick("Category", k.categoryOptions(income), l::categoryId, none = "Same as the rest", was = k.was(Tables.category, l.categoryId))
    }
}

// ---- Accounts and categories

private val ACCOUNTS = listOf("bank" to "Bank account", "card" to "Credit card", "cash" to "Cash", "loan" to "Loan")

@Composable
private fun AccountList(rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current
    val rows by load("money_account", "txn", "_link") { c -> c.companies().flatMap { id -> val b = c.books.balances(id); c.store.of(Tables.moneyAccount, listOf(id)).map { it to (b[it.id] ?: 0) } } }
    ListPage(
        rows, "accounts", "accounts", { it.first.id }, { listOf(it.first.name, it.first.lastFour) }, listOf(SortBy("Name", false, { it.first.name }) { it.first.name.lowercase() }, SortBy("Balance", true, { co.cash(it.first.companyId, it.second) }) { it.second }), company = { it.first.companyId },
        filters = listOf(FilterBy("Kind", false) { a -> PickerOption(a.first.kind, ACCOUNTS.toMap()[a.first.kind] ?: a.first.kind) }, FilterBy("Closed", false) { if (it.first.archived) PickerOption("c", "Closed") else PickerOption("n", "In use") }),
        onDelete = if (rights.edit(Area.Money)) ({ l -> core.deleteAll(l.map { it.first }) }) else null,
        onAdd = if (rights.edit(Area.Money)) ({ nav.forCompany(Area.Money) { c -> nav.open { AccountPage(null, c) } } }) else null,
        header = { shown, _ -> item("sum") { Note("Together ${co.cash(shown.sumOf { it.second })}", Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) } }, onOpen = { if (rights.edit(Area.Money)) nav.open { AccountPage(it.first.id, it.first.companyId) } },
    ) { (a, b) -> ListRow(a.name + if (a.archived) " (closed)" else "", co.with(a.companyId, ACCOUNTS.toMap()[a.kind], a.lastFour.takeIf { it.isNotBlank() }?.let { "··$it" }), co.cash(a.companyId, b), edge = if (a.archived) null else MaterialTheme.colorScheme.secondary) }
}

/** The page for a row that is only its own fields: loads it (or makes a new one), saves it, and deletes it unless it's in use. */
@Composable
fun <E : Entity> RowPage(t: TableDef<E>, id: String?, company: String, title: String, fill: (E) -> Unit = {}, ready: (E) -> Boolean, save: (Core, E) -> Unit = { c, e -> c.store.save(e) }, deletable: Boolean = true, onDeleted: () -> Unit = {}, content: @Composable ColumnScope.(Form, E, Choices) -> Unit) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm()
    val e = once(id) { c -> if (id == null) t.new(company) { fill(this) } else c.store.get(t, id) }; val k = rememberChoices(company)
    if (e == null || k == null) return Loading()
    form.changes
    FormPage(
        if (id == null) "New ${title.lowercase()}" else title, form, ready = ready(e), onSave = { core.act({ nav.back() }) { save(core, e) } },
        onDelete = if (id == null || !deletable) null else ({ core.act({ nav.back(); onDeleted() }) { core.deleting.delete(e) } }),
        deleteText = "It's removed on every device.",
    ) { content(form, e, k) }
}


@Composable
private fun AccountPage(id: String?, company: String) = RowPage(Tables.moneyAccount, id, company, "Account", ready = { it.name.isNotBlank() }) { f, a, _ ->
    f.Text("Name", a::name, caps = KeyboardCapitalization.Words)
    Side { f.Choice("Kind", ACCOUNTS, a::kind, Modifier.weight(1f)); f.Text("Last 4 digits", a::lastFour, Modifier.weight(1f), type = KeyboardType.Number) }
    Side { f.Money("Balance at the start", a::openingCents, Modifier.weight(1f), minus = true); f.Day("As of", a::openingOn, Modifier.weight(1f)) }
    Note("Put a minus before what is owed on a card or a loan.")
    f.Text("Notes", a::notes, lines = 2); f.Check("Closed", a::archived)
}

@Composable
private fun CategoryList(rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current
    val rows by load("category") { c -> c.store.of(Tables.category, c.companies()) }
    ListPage(
        rows, "categories", "categories", { it.id }, { listOf(it.name, it.taxLine) }, listOf(SortBy("Name", false, { it.name }) { it.name.lowercase() }, SortBy("Line on the tax return", false, { it.taxLine }) { it.taxLine.lowercase().ifBlank { "~" } }), company = { it.companyId }, filters = listOf(FilterBy("Kind", false) { if (it.income) PickerOption("i", "Income") else PickerOption("s", "Spending") }, FilterBy("Archived", false) { if (it.archived) PickerOption("a", "Archived") else PickerOption("n", "In use") }),
        onDelete = if (rights.edit(Area.Money)) ({ l -> core.deleteAll(l) }) else null,
        onAdd = if (rights.edit(Area.Money)) ({ nav.forCompany(Area.Money) { c -> nav.open { CategoryPage(null, c) } } }) else null, onOpen = { if (rights.edit(Area.Money)) nav.open { CategoryPage(it.id, it.companyId) } },
    ) { c -> ListRow(c.name + if (c.archived) " (archived)" else "", co.with(c.companyId, if (c.income) "Income" else "Spending"), "", c.taxLine, if (c.income) moneyIn else MaterialTheme.colorScheme.tertiary) }
}

@Composable
private fun CategoryPage(id: String?, company: String) = RowPage(Tables.category, id, company, "Category", ready = { it.name.isNotBlank() }) { f, c, _ ->
    f.Text("Name", c::name); f.Check("Income (otherwise spending)", c::income); f.Text("Line on the tax return", c::taxLine); f.Check("Archived", c::archived)
}
