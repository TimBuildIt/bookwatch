package com.bookwatch.app.ui

import com.bookwatch.app.ui.kit.Optional
import androidx.compose.runtime.key
import com.bookwatch.shared.money.formatDecimal
import com.bookwatch.shared.schema.Asset
import com.bookwatch.shared.domain.about
import com.bookwatch.shared.domain.Vehicles
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bookwatch.app.Core
import com.bookwatch.app.Paper
import com.bookwatch.app.Reader
import com.bookwatch.app.ui.kit.BigButton
import com.bookwatch.app.ui.kit.Check
import com.bookwatch.app.ui.kit.Choice
import com.bookwatch.app.ui.kit.ConfirmDeleteDialog
import com.bookwatch.app.ui.kit.Day
import com.bookwatch.app.ui.kit.FilesSection
import com.bookwatch.app.ui.kit.FilterBy
import com.bookwatch.app.ui.kit.Form
import com.bookwatch.app.ui.kit.FormPage
import com.bookwatch.app.ui.kit.ListPage
import com.bookwatch.app.ui.kit.ListRow
import com.bookwatch.app.ui.kit.Loading
import com.bookwatch.app.ui.kit.LocalCore
import com.bookwatch.app.ui.kit.LocalNav
import com.bookwatch.app.ui.kit.Money
import com.bookwatch.app.ui.kit.Nav
import com.bookwatch.app.ui.kit.Note
import com.bookwatch.app.ui.kit.Number
import com.bookwatch.app.ui.kit.Pick
import com.bookwatch.app.ui.kit.PickerOption
import com.bookwatch.app.ui.kit.Section
import com.bookwatch.app.ui.kit.Side
import com.bookwatch.app.ui.kit.SortBy
import com.bookwatch.app.ui.kit.Text
import com.bookwatch.app.ui.kit.load
import com.bookwatch.app.ui.kit.rememberForm
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.DocKind
import com.bookwatch.shared.domain.InvoiceDraft
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.domain.TaskSum
import com.bookwatch.shared.domain.isCreditNote
import com.bookwatch.shared.domain.leftOver
import com.bookwatch.shared.domain.signed
import com.bookwatch.shared.domain.statusText
import com.bookwatch.shared.domain.stillOpen
import com.bookwatch.shared.schema.Credit
import com.bookwatch.shared.schema.TxnType
import com.bookwatch.app.ui.kit.ExpandArrow
import androidx.compose.foundation.background
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.domain.totalsOf
import com.bookwatch.shared.money.formatPercent
import com.bookwatch.shared.money.formatPrice
import com.bookwatch.shared.money.formatQty
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.LineKind
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Task
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.store.link
import com.bookwatch.shared.time.formatHm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

fun areaOf(type: String) = when (type) { DocType.WORK_ORDER -> Area.Work; DocType.QUOTE, DocType.INVOICE -> Area.Sales; else -> Area.Purchasing }

fun newDoc(nav: Nav, type: String) = nav.forCompany(areaOf(type)) { c -> nav.open { NewDoc(c, type) } }
fun newInvoice(nav: Nav) = nav.forCompany(Area.Sales) { c -> nav.open { InvoiceBuilder(c, null, emptySet(), emptySet()) } }

@Composable
fun NewDoc(company: String, type: String, asset: Asset? = null) {
    val made = once(company) { it.documents.new(company, type) { asset?.let { a -> assetId = a.id; partyId = a.partyId; meterUnit = a.meterUnit.ifEmpty { "mi" } } } to emptyList<Line>() } ?: return Loading()
    DocEditor(made.first, made.second, true)
}

@Composable
fun JobsTab(rights: Rights) = DocTabs(DocType.SALES.filter { rights.view(areaOf(it)) }, rights)

@Composable
fun DocTabs(types: List<String>, rights: Rights) {
    if (types.isEmpty()) return
    TabbedPages(types.map { DocKind.of(it).plural }, types.indexOf(DocType.WORK_ORDER).coerceAtLeast(0)) { DocList(types[it], rights) }
}

@Composable
fun DocList(type: String, rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val kind = DocKind.of(type)
    class Row(val d: Document, val party: String?, val project: String?, val car: String?)
    val docs by load("document", "party", "project", "asset") { c ->
        val cars = c.store.of(Tables.asset, c.companies()).associate { it.id to it.name }
        val parties = c.store.of(Tables.party, c.companies()).associate { it.id to it.name }; val projects = c.store.of(Tables.project, c.companies()).associate { it.id to it.name }
        c.store.of(Tables.document, c.companies(), "type = ?", listOf(type)).map { Row(it, parties[it.partyId], projects[it.projectId], cars[it.assetId]) }
    }
    val money = if (kind.sales) rights.view(Area.Sales) else rights.view(Area.Purchasing)
    val who = if (kind.sales) "Customer" else "Supplier"
    ListPage(
        docs, type, kind.plural.lowercase(), { it.d.id }, { listOf(it.d.number, it.d.title, it.party, it.project, it.d.theirNumber, it.d.siteAddress, it.d.description, it.d.poNumber, it.car) },
        buildList {
            add(SortBy("Date", true, { day(it.d.date) }) { it.d.date ?: "" }); add(SortBy("Number", true, { it.d.number }) { it.d.number }); add(SortBy("Title", false, { it.d.title }) { it.d.title.lowercase().ifBlank { "~" } }); add(SortBy(who, false, { it.party }) { it.party?.lowercase() ?: "~" })
            if (kind.hasPayments) add(SortBy("Due", false, { day(it.d.dueOn) }) { it.d.dueOn ?: "9" })
            if (money) add(SortBy("Amount", true, { co.cash(it.d.companyId, it.d.totalCents) }) { it.d.totalCents })
        },
        company = { it.d.companyId }, date = { it.d.date },
        filters = listOf(
            FilterBy(who) { r -> r.d.partyId?.let { PickerOption(it, r.party ?: "?") } }, FilterBy("Project") { r -> r.d.projectId?.let { PickerOption(it, r.project ?: "?") } },
            FilterBy("Vehicle") { r -> r.d.assetId?.let { PickerOption(it, r.car ?: "?") } }, FilterBy("Status", false) { PickerOption(it.d.status, it.d.statusText()) },
        ),
        onAdd = if (rights.edit(areaOf(type))) ({ if (type == DocType.INVOICE) newInvoice(nav) else newDoc(nav, type) }) else null,
        onDelete = if (rights.edit(areaOf(type))) ({ list ->
            core.deleteAll(list.map { it.d })
        }) else null,
        actions = { list, clear ->
            if (type == DocType.WORK_ORDER && rights.edit(Area.Sales)) TextButton({
                val parties = list.map { it.d.partyId }.distinct(); val firms = list.map { it.d.companyId }.distinct()
                if (parties.size > 1 || firms.size > 1) core.say("Pick work orders of one customer at a time.") else if (list.isNotEmpty()) { clear(); nav.open { InvoiceBuilder(firms[0], parties[0], list.map { it.d.id }.toSet(), emptySet()) } }
            }) { Text("Invoice") }
        },
        empty = "No ${kind.plural.lowercase()} yet.",
        header = { shown, _ -> if (money && shown.size > 1) item("sum") { Note("${shown.size} · ${co.cash(shown.sumOf { it.d.totalCents })}", Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) } },
        onOpen = { nav.open { DocPage(it.d.id) } },
    ) { r ->
        val late = kind.hasPayments && r.d.status !in listOf("paid", "cancelled", "draft") && (r.d.dueOn ?: "9") < todayIso()
        ListRow(
            r.d.title.ifBlank { r.d.description.lines().first().ifBlank { r.party ?: r.d.number } }, co.with(r.d.companyId, r.party, r.car, r.project, r.d.number),
            if (money && r.d.totalCents != 0L) co.cash(r.d.companyId, r.d.totalCents) else r.d.statusText(),
            if (late) "Due ${day(r.d.dueOn)}" else (if (money && r.d.totalCents != 0L) r.d.statusText() + " · " else "") + day(r.d.date), if (late) statusColor("done") else statusColor(r.d.status),
        )
    }
}

@Composable
fun DocPage(id: String) {
    val loaded = once(id) { c -> c.store.get(Tables.document, id)?.let { it to c.documents.lines(id) } } ?: return Loading()
    DocEditor(loaded.first, loaded.second, false)
}

@Composable
private fun DocEditor(d: Document, first: List<Line>, start: Boolean) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val context = LocalContext.current; val form = rememberForm()
    val kind = DocKind.of(d.type); val c = d.companyId
    val k = rememberChoices(c); val rules = once(c) { it.store.link(c)?.accessRules() }
    val lines = remember { mutableStateListOf<Line>().apply { addAll(first) } }
    class Extra(val payments: List<Txn>, val paid: Long, val time: List<Triple<TimeEntry, String, Long>>, val purchases: List<Txn>, val taken: Boolean, val unbilled: Long, val status: String?, val sums: List<TaskSum>, val tasks: List<Task>, val worth: Map<String, Long?>, val credits: List<Pair<Credit, Document?>>, val credit: Long)
    // A new one becomes an ordinary one with its first save.
    var fresh by remember { mutableStateOf(start) }
    val more by load("txn", "credit", "time_entry", "time_pause", "document", "line", "task", key = d.id) { core ->
        val time = core.store.list(Tables.timeEntry, "work_order_id = ?", listOf(d.id), "start_at DESC")
        val worked = core.time.worked(time).associateBy { it.id }; val now = kotlinx.datetime.Clock.System.now()
        Extra(
            core.documents.payments(d.id), core.documents.paidCents(d), time.map { Triple(it, core.store.get(Tables.member, it.memberId)?.name.orEmpty(), worked.getValue(it.id).worked(now).inWholeMilliseconds) },
            if (d.type == DocType.WORK_ORDER) core.store.list(Tables.txn, "work_order_id = ?", listOf(d.id), "date DESC") else emptyList(), core.documents.numberTaken(d), if (d.type == DocType.WORK_ORDER && !fresh) core.billing.unbilledValue(d, core.periods) else 0, core.store.get(Tables.document, d.id)?.status, if (d.type == DocType.WORK_ORDER && !fresh) core.billing.tasks(d, core.periods) else emptyList(),
            core.documents.shownTasks(d), if (d.type == DocType.WORK_ORDER) core.billing.worth(d, core.periods).mapValues { it.value.second } else emptyMap(),
            core.documents.credits(d.id).map { it to core.store.get(Tables.document, if (it.toDocumentId == d.id) it.fromDocumentId else it.toDocumentId) }, if (kind.hasPayments && !fresh) core.documents.creditFor(d) else 0,
        )
    }
    if (k == null || rules == null) return Loading()
    // Receiving, invoicing or paying it changes its status behind this page.
    if (!fresh && !form.dirty) more?.status?.let { d.status = it }
    val edit = rules.edit(areaOf(d.type)); val prices = rules.view(if (kind.sales) Area.Sales else Area.Purchasing)
    form.changes
    // One made from another document already has all it needs; an empty one waits until something is filled in.
    LaunchedEffect(Unit) { if (start && first.isNotEmpty()) form.touched() }
    /** After what is typed here is stored. */
    fun then(run: () -> Unit) = core.act({ _: Unit -> run() }) { form.flush() }
    var using by remember { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf(false) }
    val order = d.type == DocType.WORK_ORDER
    // A work order goes to the customer with prices, or to the job without them.
    suspend fun paper(priced: Boolean): ByteArray {
        val shown = if (order && priced) core.billing.printed(core.store.get(Tables.document, d.id) ?: d, core.periods) else lines.toList()
        val firm = core.store.get(Tables.company, c)!!
        val logo = firm.logoId?.let { runCatching { core.sync.open(c, it) }.getOrNull() }?.let { Reader.decode(it, 600) }
        val cars = (shown.map { it.assetId } + d.assetId).filterNotNull().distinct().mapNotNull { core.store.get(Tables.asset, it) }.associateBy { it.id }
        return Paper(firm, d, shown, cars, core.store.get(Tables.party, d.partyId), core.documents.paidCents(d), logo, if (d.type == DocType.WORK_ORDER) core.documents.tasks(d.id) else core.documents.tasksOf(lines), priced).bytes()
    }
    val label = if (d.isCreditNote) "Credit note" else kind.label; val name = "$label ${d.number}"
    FormPage(
        if (fresh) "New ${label.lowercase()}" else d.title.ifBlank { d.number }, form, ready = d.number.isNotBlank(),
        onSave = null, auto = if (!edit) null else ({ core.store.tx { core.documents.checkTax(d); core.documents.save(d, lines.toList()) }; fresh = false }),
        onDelete = if (fresh || !edit) null else ({ core.act({ nav.back() }) { core.documents.deleteProblem(d)?.let { throw BookException(it) }; core.documents.delete(d) } }), deleteText = "$name is removed on every device. Time and purchases on it can be invoiced again.",
        actions = {
            if (!fresh) Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    fun act(run: () -> Unit) { menu = false; then(run) }
                    (if (!order) listOf(true to "") else if (prices) listOf(true to " with prices", false to " without prices") else listOf(false to "")).forEach { (priced, how) ->
                        DropdownMenuItem({ Text("Send as PDF$how") }, { act { core.act({ b: ByteArray -> context.startActivity(core.reader.openWith("$name.pdf", "application/pdf", b, true)) }) { paper(priced) } } })
                        DropdownMenuItem({ Text("Print$how") }, { act { core.act({ b: ByteArray -> Paper.print(context, name, b) }) { paper(priced) } } })
                    }
                    kind.next.filter { rules.edit(areaOf(it)) && !d.isCreditNote }.forEach { type ->
                        DropdownMenuItem({ Text("Make ${DocKind.of(type).label.lowercase()}") }, {
                            act {
                                if (type == DocType.INVOICE && d.type == DocType.WORK_ORDER) nav.open { InvoiceBuilder(c, d.partyId, setOf(d.id), emptySet()) }
                                else core.act({ made: Pair<Document, List<Line>> -> nav.open { DocEditor(made.first, made.second, true) } }) { core.documents.convert(d, type) }
                            }
                        })
                    }
                    if (edit && kind.hasPayments && d.totalCents > 0 && d.status != "draft") DropdownMenuItem({ Text("Make credit note") }, { act { core.act({ made: Pair<Document, List<Line>> -> nav.open { DocEditor(made.first, made.second, true) } }) { core.documents.creditNote(d) } } })
                }
            }
        },
    ) {
        if (more?.taken == true) Note("Another ${kind.label.lowercase()} has this number too.", error = true)
        if (!fresh && d.type == DocType.WORK_ORDER) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rules.own(Area.Time) && d.status !in listOf("invoiced", "cancelled")) BigButton("Punch in", MaterialTheme.colorScheme.primary) { then { punchIn(nav, d.id, c) } }
            if (rules.edit(Area.Sales) && (more?.unbilled ?: 0) > 0) BigButton("Invoice ${co.cash(c, more!!.unbilled)}") { then { nav.open { InvoiceBuilder(c, d.partyId, setOf(d.id), emptySet()) } } }
            if (rules.edit(Area.Money)) BigButton("Add expense", MaterialTheme.colorScheme.tertiary) { then { nav.open { TxnPage(null, c, "expense") { it.workOrderId = d.id; it.projectId = d.projectId; it.billable = true } } } }
        }
        if (!edit) ReadOnly(d, k, co) else DocHead(form, d, lines, k, rules.edit(Area.Contacts))
        val m0 = more
        val tasks = m0?.tasks.orEmpty(); val order = d.type == DocType.WORK_ORDER
        val time = m0?.time.orEmpty().map { (e, who, ms) ->
            Extra2(e.id, e.taskId, m0?.worth?.get(e.id) ?: 0, listOf(who, e.note).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "Time" }, listOfNotNull("Time", day(local(e.startAt).date.toString()), clock(e.startAt) + " – " + (e.endAt?.let { clock(it) } ?: "now"), if (e.invoiceId != null) "invoiced" else null).joinToString(" · "), ms.milliseconds.formatHm()) { nav.open { EditTime(e.id, c) } }
        }
        val bought = if (!rules.view(Area.Money)) emptyList() else m0?.purchases.orEmpty().map { t ->
            Extra2(t.id, t.taskId, if (t.type == TxnType.INCOME) -t.amountCents else t.amountCents, t.memo.ifBlank { k.was(Tables.party, t.partyId) ?: "Expense" }, listOfNotNull("Purchase", day(t.date), if (t.billable) null else "not charged on").joinToString(" · "), "") { nav.open { TxnPage(t, c, t.type) } }
        }
        Lines(form, d, lines, k, edit, prices, emptySet(), tasks, bought + time, onTask = if (fresh || !edit) null else ({ t -> then { nav.open { TaskPage(t, d, k, prices) } } }), onPunch = if (order && rules.own(Area.Time) && d.status !in listOf("invoiced", "cancelled")) ({ t -> then { punchIn(nav, d.id, c, t.id) } }) else null)
        if (order && prices && (time.isNotEmpty() || bought.isNotEmpty())) Section("") {
            val t = totalsOf(lines, 0, d.discountCents); val worked = time.sumOf { it.cents }; val paid = bought.sumOf { it.cents }
            if (lines.isNotEmpty()) Line2("Materials and charges", co.cash(c, t.subtotal))
            if (bought.isNotEmpty()) Line2("Purchases", co.cash(c, paid))
            if (time.isNotEmpty()) Line2("Time · ${m0!!.time.sumOf { it.third }.milliseconds.formatHm()}", co.cash(c, worked))
            if (t.discount != 0L) Line2("Discount", co.cash(c, -t.discount))
            Line2("Total before tax", co.cash(c, t.subtotal - t.discount + paid + worked), true)
        }
        if (edit) DocFields(form, d, lines, k, rules.edit(Area.Projects), prices)
        if (fresh) return@FormPage
        val m = more ?: return@FormPage
        if (kind.hasPayments) Section(if (d.isCreditNote) "Paid back or used" else "Payments", action = {
            if (rules.edit(Area.Money) && d.status != "cancelled" && !d.isCreditNote) TextButton({ then { core.act({ t: Txn -> nav.open { TxnPage(t, c, t.type, fresh = true) } }) { core.documents.newPayment(core.store.get(Tables.document, d.id)!!) } } }) { Text("Add payment") }
        }) {
            m.payments.forEach { t -> val back = d.signed(t) < 0; ListRow(day(t.date), listOf(if (back) "Refund" else "", t.method, t.checkNumber.takeIf { it.isNotBlank() }?.let { "#$it" }, t.memo).filter { !it.isNullOrBlank() }.joinToString(" · "), co.cash(c, d.signed(t)), modifier = Modifier.clickable { nav.open { TxnPage(t, c, t.type) } }) }
            m.credits.forEach { (x, other) -> ListRow(day(x.date), (if (d.signed(x) > 0) "Credit from " else "Credit used on ") + (other?.number ?: "?"), co.cash(c, d.signed(x)), modifier = Modifier.clickable { other?.let { o -> nav.open { DocPage(o.id) } } }) }
            val left = d.leftOver(m.paid); val open = d.stillOpen(m.paid)
            if (m.paid != 0L) Line2(if (m.paid < 0) "Paid back or used" else "Paid", co.cash(c, kotlin.math.abs(m.paid)))
            Line2(if (left > 0) "Credit left" else "Still open", co.cash(c, if (left > 0) left else open), true)
            if (rules.edit(Area.Money)) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (open > 0 && m.credit > 0) BigButton("Use credit (${co.cash(c, m.credit)})") { then { using = minOf(open, m.credit) } }
                if (left > 0 && d.status != "draft") BigButton("Pay back ${co.cash(c, left)}", MaterialTheme.colorScheme.tertiary) { then { core.act({ t: Txn -> nav.open { TxnPage(t, c, t.type, fresh = true) } }) { core.documents.refund(core.store.get(Tables.document, d.id)!!) } } }
                m.credits.filter { d.signed(it.first) > 0 }.forEach { (x, other) -> TextButton({ core.act<Unit> { core.documents.deleteCredit(x) } }) { Text("Take off credit from ${other?.number ?: "?"}") } }
            }
        }
        using?.let { most -> UseCredit(most, { using = null }) { cents -> using = null; core.act<Unit> { core.documents.useCredit(core.store.get(Tables.document, d.id)!!, cents) } } }
        FilesSection("document", d.id, c, d.projectId, edit)
    }
}

/** How much of a customer's credit goes onto this invoice. */
@Composable
private fun UseCredit(most: Long, onClose: () -> Unit, onUse: (Long) -> Unit) {
    val form = rememberForm(); val v = remember { object { var cents = most } }
    form.changes
    androidx.compose.material3.AlertDialog(onClose, title = { Text("Use credit") }, text = { form.Money("How much", v::cents) },
        confirmButton = { TextButton({ onUse(v.cents) }, enabled = form.readable && v.cents in 1..most) { Text("Use") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

/** A row on a work order that isn't a line: time or a purchase. */
private class Extra2(val id: String, val taskId: String?, val cents: Long, val title: String, val detail: String, val amount: String, val open: () -> Unit)

/** One part of a work order: its name, its own hourly rate and whether it is finished. */
@Composable
private fun TaskPage(task: Task?, order: Document, k: Choices, prices: Boolean) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm()
    val t = once(task?.id) { c -> task?.let { c.store.get(Tables.task, it.id) } ?: Tables.task.new(order.companyId) { documentId = order.id; position = (c.documents.tasks(order.id).maxOfOrNull { it.position } ?: -1) + 1 } } ?: return Loading()
    form.changes
    FormPage(
        if (task == null) "New group" else "Group", form, ready = t.name.isNotBlank(), onSave = null, auto = { core.store.save(t) },
        onDelete = if (task == null) null else ({ core.act({ nav.back() }) { core.store.delete(t) } }), deleteText = "Its time, lines and purchases stay on the work order.",
    ) {
        form.Text("Name, like Electrical", t::name)
        if (prices) form.Pick("Hourly rate", k.rates, t::rateId, none = "The work order's", was = k.was(Tables.rate, t.rateId))
        form.Text("Notes", t::notes, lines = 2)
        if (task != null) form.Check("Finished: not offered for new time", t::done)
    }
}

@Composable
private fun ReadOnly(d: Document, k: Choices, co: Companies) = Section("") {
    listOf("Status" to DocKind.of(d.type).statusLabel(d.status), "With" to k.was(Tables.party, d.partyId), "Title" to d.title, "Number" to d.number, "Vehicle or asset" to k.assets.firstOrNull { it.id == d.assetId }?.about().orEmpty().ifEmpty { k.was(Tables.asset, d.assetId) }, "Meter" to d.meter?.let { "${formatDecimal(it, 1, 0)} ${d.meterUnit}" }, "PO number" to d.poNumber, "Date" to day(d.date), "Due" to day(d.dueOn), "Planned for" to day(d.scheduledOn), "Project" to k.was(Tables.project, d.projectId), "Where" to d.siteAddress, "What has to be done" to d.description, "Notes" to d.notes)
        .forEach { (a, b) -> if (!b.isNullOrBlank()) { Note(a); Text(b, Modifier.padding(bottom = 6.dp)) } }
}

@Composable
private fun DocHead(form: Form, d: Document, lines: List<Line>, k: Choices, contacts: Boolean) {
    val core = LocalCore.current; val kind = DocKind.of(d.type); val customer = kind.sales
    // Who it's for decides the tax and when it is due.
    fun follow() = core.act({ _: Unit -> form.touched() }) { if (customer) core.documents.retax(d, lines, core.documents.usualTax(d.companyId, d.partyId)); core.documents.setDue(d) }
    form.Pick(if (customer) "Customer" else "Supplier", if (customer) k.customers else k.suppliers, d::partyId, was = k.was(Tables.party, d.partyId), onAdd = if (contacts) ({ d.partyId = k.addParty(it) }) else null, onChange = { follow() })
    form.Text("Title", d::title, hint = "Left empty, it's made from the lines.")
    VehicleFields(form, d, k, onOwner = { p -> if (customer && d.partyId == null) { d.partyId = p; follow() } })
    form.Choice("Status", kind.statuses.filter { !kind.hasPayments || it.first !in listOf("partial", "paid") || it.first == d.status }, d::status)
}

/** Which vehicle (or other asset) the whole document is for, and what its meter said. Its owner becomes the customer when none is picked. */
@Composable
private fun VehicleFields(form: Form, d: Document, k: Choices, onOwner: (String) -> Unit = {}) {
    val sale = DocKind.of(d.type).sales
    val add = mayAdd(d.companyId, Area.Assets)
    form.changes
    fun picked(id: String?) { val a = k.assets.firstOrNull { it.id == id }; d.meter = null; d.meterUnit = a?.meterUnit.orEmpty().ifEmpty { k.distance }; a?.partyId?.let(onOwner) }
    val unit = if (d.meter != null) d.meterUnit else k.assets.firstOrNull { it.id == d.assetId }?.meterUnit.orEmpty()
    Side {
        form.Pick("Vehicle or asset", k.assetsFor(if (sale) d.partyId else null), d::assetId, Modifier.weight(1.6f), was = k.was(Tables.asset, d.assetId), onAdd = if (add) ({ d.assetId = k.addAsset(it, if (sale) d.partyId else null); picked(d.assetId) }) else null, onChange = ::picked)
        if (d.assetId != null && unit.isNotEmpty()) key(d.assetId) { form.Optional("${Vehicles.reading(unit)} on it", 1, d::meter, Modifier.weight(1f)) }
    }
}

/** The rest, under the lines because it is changed less often. */
@Composable
private fun DocFields(form: Form, d: Document, lines: List<Line>, k: Choices, projects: Boolean, prices: Boolean, title: Boolean = false) {
    val core = LocalCore.current; val kind = DocKind.of(d.type); val customer = kind.sales
    if (title) { form.Text("Title", d::title, hint = "Left empty, it's made from the lines."); VehicleFields(form, d, k) }
    Side { form.Text("Number", d::number, Modifier.weight(1f)); if (d.type != DocType.PURCHASE_ORDER) form.Text(if (customer) "Customer's PO number" else "PO number", d::poNumber, Modifier.weight(1f)) }
    Side {
        form.Day("Date", d::date, Modifier.weight(1f))
        if (kind.hasPayments) form.Day("Due", d::dueOn, Modifier.weight(1f)) else if (d.type == DocType.WORK_ORDER) form.Day("Planned for", d::scheduledOn, Modifier.weight(1f))
    }
    form.Pick("Project", k.projects, d::projectId, was = k.was(Tables.project, d.projectId), onAdd = if (projects) ({ d.projectId = k.addProject(it, d.partyId) }) else null)
    if (d.type == DocType.WORK_ORDER) Side {
        form.Pick("Assigned to", k.members, d::assignedTo, Modifier.weight(1f), was = k.was(Tables.member, d.assignedTo))
        if (prices) form.Pick("Hourly rate", k.rates, d::rateId, Modifier.weight(1f), none = "The usual", was = k.was(Tables.rate, d.rateId))
    }
    if (customer) form.Text("Where the work is", d::siteAddress) else form.Text("Their number", d::theirNumber)
    if (prices) Side {
        form.Pick("Sales tax", k.taxes, d::taxRateId, Modifier.weight(1f), none = "No tax", was = k.was(Tables.taxRate, d.taxRateId), onChange = { core.act({ _: Unit -> form.touched() }) { core.documents.retax(d, lines, d.taxRateId) } })
        form.Money("Discount", d::discountCents, Modifier.weight(1f))
    }
    form.Text(if (d.type == DocType.WORK_ORDER) "What has to be done" else "Description", d::description, lines = 2)
    form.Text(if (d.type == DocType.WORK_ORDER || !customer) "Notes" else "Notes for ourselves", d::notes)
    if (d.type == DocType.QUOTE || d.type == DocType.INVOICE) form.Text("Printed at the bottom", d::terms)
}

/** The lines with their sum. Tap one to change it. [fixed] ones stand for hours, so their quantity can't be typed over. */
@Composable
private fun Lines(form: Form, d: Document, lines: SnapshotStateList<Line>, k: Choices, edit: Boolean, prices: Boolean, fixed: Set<String>, tasks: List<Task> = emptyList(), extras: List<Extra2> = emptyList(), onTask: ((Task?) -> Unit)? = null, onPunch: ((Task) -> Unit)? = null) {
    var shut by remember { mutableStateOf(emptySet<String>()) }
    var dropping by remember { mutableStateOf<Task?>(null) }; val core = LocalCore.current
    dropping?.let { t ->
        ConfirmDeleteDialog("Delete the group “${t.name}”?", "What is in it stays, in no group.", {
            dropping = null
            lines.filter { it.taskId == t.id }.forEach { it.taskId = null }; form.touched()
            // One that came along from a work order only disappears here.
            if (t.documentId == d.id) core.act { form.flush(); core.store.delete(t) }
        }, { dropping = null })
    }
    val nav = LocalNav.current; val co = LocalCompanies.current; val c = d.companyId
    form.changes
    Section("Lines", action = {
        val tax = k.taxRate(d.taxRateId)
        if (edit && onTask != null) TextButton({ onTask(null) }) { Text("Add group") }
        if (edit) TextButton({ nav.open { LinePage(Tables.line.new(c) { taxable = tax?.taxMaterials == true }, d, k, prices, false, null, tasks) { lines += it; form.touched() } } }) { Text("Add line") }
    }) {
        // Everything is in this one list. Tasks only sort it a little: what is in none comes first, then each task under its name.
        fun under(id: String?) = id?.takeIf { x -> tasks.any { it.id == x } }
        @Composable fun rows(id: String?) {
            lines.toList().filter { under(it.taskId) == id }.forEach { LineRow(form, it, d, lines, k, edit, prices, fixed, tasks); HorizontalDivider() }
            extras.filter { under(it.taskId) == id }.forEach { x -> ListRow(x.title, listOf(x.detail, x.amount.takeIf { prices && x.cents != 0L }).filter { !it.isNullOrBlank() }.joinToString(" · "), if (prices && x.cents != 0L) co.cash(c, x.cents) else x.amount, modifier = Modifier.clickable(onClick = x.open)); HorizontalDivider() }
        }
        rows(null)
        tasks.forEach { t ->
            val own = t.documentId == d.id; val inside = lines.filter { it.taskId == t.id }; val more = extras.filter { it.taskId == t.id }
            if (!own && inside.isEmpty() && more.isEmpty()) return@forEach
            var menu by remember(t.id) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable { shut = if (t.id in shut) shut - t.id else shut + t.id }, verticalAlignment = Alignment.CenterVertically) {
                ExpandArrow(t.id !in shut, Modifier.padding(8.dp)); Text(t.name + if (t.done) " (finished)" else "", Modifier.weight(1f).padding(vertical = 12.dp), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                if (prices) Text(co.cash(c, inside.sumOf { it.amountCents } + more.sumOf { it.cents }), Modifier.padding(end = if (edit) 0.dp else 16.dp), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                if (edit) Box {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "${t.name}: more") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Add line") }, { menu = false; nav.open { LinePage(Tables.line.new(c) { taskId = t.id; taxable = k.taxRate(d.taxRateId)?.taxMaterials == true }, d, k, prices, false, null, tasks) { lines += it; form.touched() } } })
                        if (onPunch != null && !t.done) DropdownMenuItem({ Text("Punch in") }, { menu = false; onPunch(t) })
                        if (onTask != null && own) DropdownMenuItem({ Text("Edit group") }, { menu = false; onTask(t) })
                        DropdownMenuItem({ Text("Delete group") }, { menu = false; dropping = t })
                    }
                }
            }
            if (t.id !in shut) androidx.compose.foundation.layout.Column(Modifier.padding(start = 16.dp)) { rows(t.id) }
        }
        if (lines.isEmpty() && extras.isEmpty()) Note("No lines yet.")
        if (prices && lines.isNotEmpty() && extras.isEmpty()) { HorizontalDivider(Modifier.padding(vertical = 4.dp)); Sums(d, lines) }
    }
}

@Composable
private fun LineRow(form: Form, l: Line, d: Document, lines: SnapshotStateList<Line>, k: Choices, edit: Boolean, prices: Boolean, fixed: Set<String>, tasks: List<Task>) {
    val nav = LocalNav.current; val co = LocalCompanies.current; val c = d.companyId
            ListRow(
                l.description.ifBlank { "Line ${lines.indexOf(l) + 1}" }, listOfNotNull(l.date?.let(::day), "${formatQty(l.qty)} ${l.unit}".trim() + if (prices) " × ${formatPrice(l.unitPrice, co.sign(c))}" else "", l.markupPercent.takeIf { it != 0L && prices }?.let { "+ ${formatPercent(it)}" }, l.about(k.was(Tables.asset, l.assetId)).takeIf { it.isNotEmpty() }, l.note.ifBlank { null }).joinToString(" · "),
                if (prices) co.cash(c, l.amountCents) else "", if (prices && l.taxable && d.taxPercent != 0L) "taxed" else "",
                modifier = if (edit) Modifier.clickable {
                    val copy = Tables.line.new(c) { values.putAll(l.values) }
                    nav.open { LinePage(copy, d, k, prices, l.id in fixed, { lines.remove(l); form.touched() }, tasks) { n -> lines[lines.indexOf(l)] = n; form.touched() } }
                } else Modifier,
            )
}

@Composable
private fun Sums(d: Document, lines: List<Line>) {
    val co = LocalCompanies.current; val c = d.companyId
            val t = totalsOf(lines, d.taxPercent, d.discountCents)
            if (t.discount != 0L || t.tax != 0L) Line2("Subtotal", co.cash(c, t.subtotal))
            if (t.discount != 0L) Line2("Discount", co.cash(c, -t.discount))
            if (d.taxPercent != 0L) Line2("Tax ${formatPercent(d.taxPercent)}", co.cash(c, t.tax))
            Line2("Total", co.cash(c, t.total), true)
}

@Composable
private fun LinePage(l: Line, d: Document, k: Choices, prices: Boolean, hours: Boolean, onRemove: (() -> Unit)?, tasks: List<Task> = emptyList(), onDone: (Line) -> Unit) {
    val nav = LocalNav.current; val co = LocalCompanies.current; val form = rememberForm(); val buying = !DocKind.of(d.type).sales
    FormPage(if (onRemove == null) "New line" else "Line", form, keep = true, ready = l.description.isNotBlank().also { form.changes }, onSave = { onDone(l.recalculate()); nav.back() }, onDelete = onRemove?.let { { it(); nav.back() } }, deleteText = if (hours) "Its hours stay and can be invoiced later." else "The line is removed from this document.") {
        fun use(id: String?) { k.items.firstOrNull { it.id == id }?.let { i ->
                l.kind = LineKind.ITEM; l.description = listOf(i.name, i.size).filter { it.isNotBlank() }.joinToString(", "); l.unit = i.unit; l.unitCost = i.costPrice; l.partNumber = i.partNumber
                l.unitPrice = if (buying || i.markupPercent != 0L) i.costPrice else i.sellPrice; l.markupPercent = if (buying) 0 else i.markupPercent; l.taxable = i.taxable && k.taxRate(d.taxRateId)?.taxMaterials == true
        } }
        if (!hours && k.items.isNotEmpty()) form.Pick("Item from inventory", k.itemOptions, l::itemId, none = "Not from inventory", was = k.was(Tables.item, l.itemId), onChange = ::use)
        // Not every state taxes labor the same as materials, so it matters which of the two this is.
        if (!hours && l.itemId == null && !buying && l.kind in listOf(LineKind.OTHER, LineKind.LABOR, LineKind.ITEM)) form.Choice("Kind", listOf(LineKind.OTHER to "Material or other", LineKind.LABOR to "Labor"), androidx.compose.runtime.remember(l) {
            object { var v: String get() = if (l.kind == LineKind.LABOR) LineKind.LABOR else LineKind.OTHER; set(x) { l.kind = x; if (x == LineKind.LABOR && l.unit.isBlank()) l.unit = "hr"; k.taxRate(d.taxRateId).let { l.taxable = it != null && if (x == LineKind.LABOR) it.taxLabor else it.taxMaterials } } }
        }::v)
        form.Text("Item", l::description, lines = 2)
        // What is in the inventory is offered while typing.
        val words = l.description.lowercase().split(' ', '\n').filter { it.isNotBlank() }
        if (!hours && l.itemId == null && l.kind != LineKind.LABOR && words.isNotEmpty()) k.itemOptions.filter { o -> words.all { it in o.label.lowercase() } }.take(5).forEach { o ->
            Text(o.label, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable { l.itemId = o.id; use(o.id); form.touched() }.padding(horizontal = 14.dp, vertical = 11.dp)); HorizontalDivider()
        }
        form.Text("Note", l::note, lines = 1)
        if (tasks.isNotEmpty()) form.Pick("Group", tasks.map { PickerOption(it.id, it.name) }, l::taskId, none = "No group", was = k.was(Tables.task, l.taskId))
        Side { form.Number("Quantity", 3, { l.qty }, { l.qty = it ?: 0 }, Modifier.weight(1f), enabled = !hours, zero = true); form.Text("Unit", l::unit, Modifier.weight(1f), caps = androidx.compose.ui.text.input.KeyboardCapitalization.None) }
        // The usual units and the ones used before; anything else can be typed.
        val units = k.units.filter { it.contains(l.unit.trim(), true) }
        if (!hours && l.unit !in units) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) { units.forEach { u -> TextButton({ l.unit = u; form.touched() }) { Text(u) } } }
        if (prices) {
            Side { form.Number("Price each", 4, l::unitPrice, Modifier.weight(1f), minus = true); if (!buying) form.Number("Markup, %", 3, l::markupPercent, Modifier.weight(1f)) }
            if (!buying) form.Number("What it costs us, each", 4, l::unitCost)
            form.Check("Taxed", l::taxable)
        }
        Side { form.Text("Part number", l::partNumber, Modifier.weight(1f), caps = androidx.compose.ui.text.input.KeyboardCapitalization.Characters); form.Text("PO number", l::poNumber, Modifier.weight(1f)) }
        val whole = k.assets.firstOrNull { it.id == d.assetId }; val unit = if (l.meter != null) l.meterUnit else k.assets.firstOrNull { it.id == l.assetId }?.meterUnit.orEmpty()
        Side {
            form.Pick("Vehicle or asset", k.assetsFor(if (buying) null else d.partyId), l::assetId, Modifier.weight(1.6f), none = whole?.let { "Same: ${it.name}" } ?: "None", was = k.was(Tables.asset, l.assetId), onChange = { id -> l.meter = null; l.meterUnit = k.assets.firstOrNull { it.id == id }?.meterUnit.orEmpty().ifEmpty { k.distance } })
            if (l.assetId != null && unit.isNotEmpty()) key(l.assetId) { form.Optional("${Vehicles.reading(unit)} on it", 1, l::meter, Modifier.weight(1f)) }
        }
        form.Day("Date", l::date)
        if (buying && prices) { form.Pick("Category", k.categoryOptions(false), l::categoryId, was = k.was(Tables.category, l.categoryId)); form.Pick("Project", k.projects, l::projectId, was = k.was(Tables.project, l.projectId)) }
        if (prices) { form.changes; Line2("Amount", co.cash(d.companyId, com.bookwatch.shared.money.lineAmount(l.qty, l.unitPrice, l.markupPercent)), true) }
    }
}

/** Everything about a new invoice on one page: who, which work and time, how it is listed, and the lines themselves. */
@Composable
fun InvoiceBuilder(company: String, party: String?, orders: Set<String>, entries: Set<String>) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val form = rememberForm()
    val k = rememberChoices(company)
    class Picks { var partyId: String? = party; var style = LaborLines.PerDay.name; var markup = 0L; var close = true }
    val p = remember { Picks() }
    var order by remember { mutableStateOf(orders) }
    var entry by remember { mutableStateOf(entries) }
    var round by remember { mutableStateOf(0) }
    class Sources(val orders: List<Pair<Document, Long>>, val time: List<TimeEntry>)
    val src = once(company) { c ->
        p.markup = c.store.get(Tables.company, company)?.defaultMarkupPercent ?: 0
        // Time picked on the calendar can be on a work order; it shows here too.
        Sources(
            c.store.of(Tables.document, listOf(company), "type = 'work_order' AND status NOT IN ('invoiced', 'cancelled')", order = "date").map { it to c.billing.unbilledValue(it, c.periods) },
            c.billing.unbilledTime(company, "1=1", emptyList()).filter { it.workOrderId == null || it.id in entries },
        )
    }
    var draft by remember { mutableStateOf<InvoiceDraft?>(null) }
    // What the draft said by itself, to tell what a person changed since.
    var asMade by remember { mutableStateOf(emptyMap<String, Any?>()) }
    val lines = remember { mutableStateListOf<Line>() }
    if (k == null || src == null) return Loading()
    LaunchedEffect(order, entry, round, p.partyId) {
        val made = withContext(Dispatchers.IO) {
            val ids = if (order.isNotEmpty()) entry + core.billing.unbilledTime(company, "work_order_id IN (${order.joinToString { "?" }})", order.toList()).map { it.id } else entry
            core.billing.draft(company, p.partyId, order.mapNotNull { core.store.get(Tables.document, it) }, ids, LaborLines.valueOf(p.style), p.markup, core.periods)
        }
        // What was typed into the invoice itself stays while picking.
        draft?.document?.let { old -> made.document.apply { number = old.number; date = old.date; dueOn = old.dueOn; notes = old.notes; terms = old.terms; discountCents = old.discountCents } }
        val now = made.document.values.toMap()
        draft?.document?.values?.let { old -> TYPED.forEach { c -> if (old[c] != asMade[c]) made.document.values[c] = old[c] } }
        asMade = now
        draft = made; lines.clear(); lines.addAll(made.lines)
        if (made.lines.isNotEmpty()) form.touched()
    }
    val dr = draft ?: return Loading()
    val d = dr.document
    val save = { status: String ->
        core.act({ nav.replace { DocPage(d.id) }; core.say("Invoice ${d.number} saved.") }) { d.partyId = p.partyId; d.status = status; core.billing.commit(dr, d, lines.toList(), p.close) }
    }
    form.changes
    FormPage("New invoice", form, saveLabel = "Create", onSave = { save("sent") }, ready = p.partyId != null && lines.isNotEmpty() && d.number.isNotBlank(), actions = { TextButton({ save("draft") }, enabled = form.readable && p.partyId != null && lines.isNotEmpty()) { Text("Draft") } }) {
        form.Pick("Customer", k.customers, p::partyId, none = null, was = k.was(Tables.party, p.partyId), onAdd = { p.partyId = k.addParty(it); order = emptySet(); entry = emptySet(); round++ }, onChange = { order = emptySet(); entry = emptySet(); round++ })
        val mine = src.orders.filter { it.first.partyId == p.partyId }; val loose = src.time.filter { it.partyId == p.partyId }
        if (p.partyId != null && mine.isEmpty() && loose.isEmpty()) Note("Nothing is waiting to be invoiced for this customer. You can still add lines.", Modifier.padding(vertical = 6.dp))
        if (mine.isNotEmpty()) Section("Work orders") {
            mine.forEach { (o, value) -> Pickable(o.id in order, o.title.ifBlank { title(o)!! }, "${o.number} · ${DocKind.WorkOrder.statusLabel(o.status)}", co.cash(company, value)) { order = if (o.id in order) order - o.id else order + o.id } }
        }
        if (loose.isNotEmpty()) Section("Time", action = { TextButton({ entry = if (entry.isEmpty()) loose.map { it.id }.toSet() else emptySet() }) { Text(if (entry.isEmpty()) "All" else "None") } }) {
            loose.forEach { e -> Pickable(e.id in entry, "${day(local(e.startAt).date.toString())}, ${clock(e.startAt)} – ${clock(e.endAt!!)}", e.note, "") { entry = if (e.id in entry) entry - e.id else entry + e.id } }
        }
        Side {
            form.Choice("Hours", LaborLines.entries.map { it.name to it.label }, androidx.compose.runtime.remember { object { var v: String get() = p.style; set(x) { p.style = x; round++ } } }::v, Modifier.weight(1f))
            form.Number("Markup on purchases, %", 3, { p.markup }, { p.markup = it ?: 0; round++ }, Modifier.weight(1f))
        }
        Lines(form, d, lines, k, true, true, dr.timeLines.keys, once(lines.mapNotNull { it.taskId }.toSet()) { it.documents.tasksOf(lines.toList()) }.orEmpty())
        androidx.compose.runtime.key(d) { DocFields(form, d, lines, k, true, true, title = true) }
        if (order.isNotEmpty()) form.Check("Close work orders that have nothing left to invoice", p::close)
    }
}

private val TYPED = listOf("title", "po_number", "asset_id", "meter", "meter_unit")

@Composable
private fun Pickable(on: Boolean, title: String, detail: String, end: String, toggle: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
    Checkbox(on, { toggle() }); ListRow(title, detail, end)
}
