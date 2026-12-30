package com.bookwatch.app.ui

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bookwatch.app.ui.kit.Check
import com.bookwatch.app.ui.kit.DateBox
import com.bookwatch.app.ui.kit.DurationBox
import com.bookwatch.app.ui.kit.FilesSection
import com.bookwatch.app.ui.kit.FilterBy
import com.bookwatch.app.ui.kit.FormPage
import com.bookwatch.app.ui.kit.ListPage
import com.bookwatch.app.ui.kit.ListRow
import com.bookwatch.app.ui.kit.Loading
import com.bookwatch.app.ui.kit.LocalCore
import com.bookwatch.app.ui.kit.LocalNav
import com.bookwatch.app.ui.kit.Note
import com.bookwatch.app.ui.kit.Number
import com.bookwatch.app.ui.kit.Pick
import com.bookwatch.app.ui.kit.PickerOption
import com.bookwatch.app.ui.kit.Section
import com.bookwatch.app.ui.kit.Side
import com.bookwatch.app.ui.kit.SortBy
import com.bookwatch.app.ui.kit.Text
import com.bookwatch.app.ui.kit.TimeBox
import com.bookwatch.app.ui.kit.load
import com.bookwatch.app.ui.kit.rememberForm
import com.bookwatch.app.ui.kit.rememberPeriodFling
import com.bookwatch.app.ui.theme.StatusColors
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.pay.BillingStatus
import com.bookwatch.shared.pay.Timesheet
import com.bookwatch.shared.pay.Worked
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.TimePause
import com.bookwatch.shared.store.link
import com.bookwatch.shared.time.formatHm
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

private class Entry(val w: Worked, val party: String?, val order: String?, val orderId: String?, val project: String?, val who: String?, val billable: Boolean, val hours: kotlin.time.Duration, val cents: Long?, val taskId: String?, val task: String?) {
    val date get() = w.start.toLocalDateTime(zone).date
}
private const val MIDDLE = 1200

@Composable
fun TimeTab(rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf(PeriodKind.Month) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val pagers = PeriodKind.entries.associateWith { rememberPagerState(MIDDLE) { MIDDLE * 2 } }
    val pager = pagers.getValue(kind)
    val (from, to) = periodAt(core, kind, pager.currentPage - MIDDLE)
    LaunchedEffect(from, kind) { if (picked?.let { it < from.toString() || it >= to.toString() } == true) picked = null }
    // While the next period is being looked up the last one's rows would be wrong, so the list waits for its own.
    val data by load("time_entry", "time_pause", "document", "task", "party", "project", "member", key = from to kind) { c ->
        val s = c.time.timesheet(c.companies(), from, to, c.periods)
        val rows = c.store.of(Tables.timeEntry, c.companies()).associateBy { it.id }
        val me = c.companies().mapNotNull { c.store.link(it)?.memberId }
        from to s.entries(from, to).map { w ->
            val r = rows[w.id]
            Entry(
                w, w.work.clientId?.let { c.store.get(Tables.party, it)?.name } ?: r?.mirrorCompany?.ifBlank { null }, title(c.store.get(Tables.document, w.work.workOrderId)), w.work.workOrderId, w.work.projectId?.let { c.store.get(Tables.project, it)?.name },
                if (w.memberId in me) null else c.store.get(Tables.member, w.memberId)?.name, r?.billable != false, s.entryWorked(w.id, from, to), s.entryAmount(w.id, from, to), r?.taskId, c.store.get(Tables.task, r?.taskId)?.name,
            )
        }
    }
    val money = rights.view(Area.Sales)
    ListPage(
        items = data?.takeIf { it.first == from }?.second, key = "time", noun = "entries", id = { it.w.id }, pinned = true,
        text = { listOf(it.party, it.order, it.task, it.project, it.who, it.w.note) },
        sorts = listOf<SortBy<Entry>>(
            SortBy("Date", true, { Fmt.dayShort(it.date) }) { it.w.start },
            SortBy("Hours", true, { it.hours.formatHm() }) { it.hours },
            SortBy("Customer", false, { it.party }) { it.party?.lowercase() ?: "~" },
        ) + if (money) listOf(SortBy<Entry>("Amount", true, { e -> e.cents?.let { co.cash(e.w.companyId, it) } }) { it.cents ?: 0 }) else emptyList(),
        company = { it.w.companyId },
        filters = listOf(
            FilterBy("Customer") { e -> e.w.work.clientId?.let { PickerOption(it, e.party ?: "?") } },
            FilterBy("Project") { e -> e.w.work.projectId?.let { PickerOption(it, e.project ?: "?") } },
            FilterBy("Work order") { e -> e.orderId?.let { PickerOption(it, e.order ?: "?") } },
            FilterBy("Group") { e -> e.task?.let { PickerOption(it, it) } },
            FilterBy("Who") { e -> e.w.memberId?.let { PickerOption(it, e.who ?: "Me") } },
            FilterBy("Status", false) { e -> PickerOption(e.w.billingStatus.name, e.w.billingStatus.label) },
        ),
        onAdd = { nav.forCompany(Area.Time, own = true) { c -> nav.open { EditTime(null, c, picked) } } },
        onDelete = { list -> core.act { core.store.tx { list.forEach { e -> core.store.get(Tables.timeEntry, e.w.id)?.let(core.time::delete) } } } },
        actions = { list, clear ->
            if (rights.edit(Area.Sales)) TextButton({
                val parties = list.map { it.w.work.clientId }.distinct(); val firms = list.map { it.w.companyId }.distinct()
                when {
                    firms.size > 1 -> core.say("Pick time of one company at a time.")
                    parties.size > 1 -> core.say("Pick time of one customer at a time.")
                    list.any { it.w.billingStatus != BillingStatus.Unbilled } -> core.say("Some of this time is on an invoice already.")
                    list.isNotEmpty() -> { clear(); nav.open { InvoiceBuilder(firms[0], parties[0], emptySet(), list.map { it.w.id }.toSet()) } }
                }
            }) { Text("Invoice") }
        },
        empty = "No time in this period.",
        only = picked?.let { d -> { e: Entry -> e.date.toString() == d } },
        onOpen = { e -> nav.open { EditTime(e.w.id, e.w.companyId) } },
        header = { _, passes ->
            item("modes") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Earlier") }
                    Text(if (kind == PeriodKind.Month) "${Fmt.monthShort(from)} ${from.year}" else periodTitle(kind, from, to), Modifier.weight(1f).clickable { scope.launch { pager.animateScrollToPage(MIDDLE) } }, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    IconButton({ scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Later") }
                    listOf(PeriodKind.Week, PeriodKind.Month, PeriodKind.Year).forEach { k -> FilterChip(kind == k, { kind = k }, { Text(k.name) }, Modifier.padding(start = 4.dp)) }
                }
            }
            item("calendar") {
                val ids = data?.second.orEmpty().filter(passes).map { it.w.id }.toSet()
                val whole = data?.second.orEmpty().size == ids.size
                androidx.compose.runtime.key(kind) {
                    HorizontalPager(pager, Modifier.fillMaxWidth(), flingBehavior = rememberPeriodFling(pager, kind), beyondViewportPageCount = 1) { page ->
                        val (a, b) = periodAt(core, kind, page - MIDDLE)
                        val sheet by load("time_entry", "time_pause", "document", key = a) { c -> c.time.timesheet(c.companies(), a, b, c.periods) }
                        // The filters are known for the period in view; its neighbors show everything until they are reached.
                        val filter: (Worked) -> Boolean = if (a == from && !whole) ({ it.id in ids }) else ({ true })
                        Column(Modifier.padding(horizontal = 12.dp)) {
                            if (kind == PeriodKind.Year) YearGrid(a, sheet, filter, picked, core.settings.now.firstDayOfWeek.ordinal, { picked = if (picked == it.toString()) null else it.toString() }) { m -> kind = PeriodKind.Month; val t = local(System.currentTimeMillis()).date; scope.launch { pagers.getValue(PeriodKind.Month).scrollToPage(MIDDLE + (m.year - t.year) * 12 + m.monthNumber - t.monthNumber) } }
                            else DayGrid(a, b, kind == PeriodKind.Month, sheet, filter, picked, core.settings.now.firstDayOfWeek.ordinal) { picked = if (picked == it.toString()) null else it.toString() }
                            val t = sheet?.totals(a, b, filter)
                            Row(Modifier.padding(vertical = 8.dp)) { Tiles(Tile(t?.worked?.formatHm() ?: "…", "Worked"), if (money) Tile(co.cash(t?.amountCents ?: 0), "Worth") else null, if (money) Tile(t?.unbilled?.formatHm() ?: "…", "Not invoiced") else null) }
                        }
                    }
                }
            }
        },
    ) { e ->
        ListRow(
            e.party ?: e.order ?: co.name(e.w.companyId), co.with(e.w.companyId, e.order.takeIf { e.party != null }, e.task, e.who, e.w.note),
            e.hours.formatHm(), "${Fmt.dayShort(e.date).substringAfter(", ")} ${clock(e.w.start.toEpochMilliseconds())}" + if (money && e.cents != null) " · ${co.cash(e.w.companyId, e.cents)}" else "",
            if (!money || !e.billable) MaterialTheme.colorScheme.outline else when (e.w.billingStatus) { BillingStatus.Unbilled -> StatusColors.Unbilled; BillingStatus.Invoiced -> StatusColors.Invoiced; BillingStatus.Paid -> StatusColors.Paid },
        )
    }
}

/** Under the hours: how much of the day is not invoiced, invoiced and paid. */
@Composable
private fun StatusBar(t: com.bookwatch.shared.pay.DayTotals?) = Row(Modifier.fillMaxWidth().height(4.dp)) {
    if (t != null) listOf(t.unbilled to StatusColors.Unbilled, t.invoiced to StatusColors.Invoiced, t.paid to StatusColors.Paid).forEach { (d, c) -> if (d.inWholeSeconds > 0) Box(Modifier.weight(d.inWholeSeconds.toFloat()).height(4.dp).background(c)) }
}

@Composable
private fun DayGrid(from: LocalDate, to: LocalDate, month: Boolean, sheet: Timesheet?, filter: (Worked) -> Boolean, picked: String?, first: Int, onPick: (LocalDate) -> Unit) {
    val totals = remember(sheet, filter) { sheet?.dayTotals(filter).orEmpty() }
    val today = local(System.currentTimeMillis()).date
    val start = if (month) from.minus((from.dayOfWeek.ordinal - first + 7) % 7, DateTimeUnit.DAY) else from
    Row { repeat(7) { Note(Fmt.weekday(start.plus(it, DateTimeUnit.DAY)), Modifier.weight(1f).padding(4.dp)) } }
    // Always six weeks, so the page doesn't jump while swiping between months.
    repeat(if (month) 6 else 1) { week ->
        Row {
            repeat(7) { i ->
                val d = start.plus(week * 7 + i, DateTimeUnit.DAY)
                val inside = d >= from && d < to
                val t = totals[d].takeIf { inside }
                Column(
                    Modifier.weight(1f).height(if (month) 46.dp else 64.dp).padding(1.dp)
                        .background(if (d.toString() == picked) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f) else if (inside) MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.ui.graphics.Color.Transparent)
                        .then(if (d == today) Modifier.border(2.dp, MaterialTheme.colorScheme.primary) else Modifier).then(if (inside) Modifier.clickable { onPick(d) } else Modifier),
                    Arrangement.SpaceBetween,
                ) {
                    if (inside) {
                        Text("${d.dayOfMonth}", Modifier.padding(start = 4.dp, top = 1.dp), style = MaterialTheme.typography.labelSmall)
                        Text(t?.worked?.takeIf { it.inWholeMinutes > 0 }?.formatHm().orEmpty(), Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1)
                        StatusBar(t)
                    }
                }
            }
        }
    }
}

/** All twelve months with every day in them. A tap on a day picks it, a tap on a month's name opens that month. */
@Composable
private fun YearGrid(from: LocalDate, sheet: Timesheet?, filter: (Worked) -> Boolean, picked: String?, first: Int, onDay: (LocalDate) -> Unit, onMonth: (LocalDate) -> Unit) = Column {
    val totals = remember(sheet, filter) { sheet?.dayTotals(filter).orEmpty() }
    repeat(4) { r ->
        Row(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(10.dp)) { repeat(3) { c -> SmallMonth(from.plus(r * 3 + c, DateTimeUnit.MONTH), totals, picked, first, Modifier.weight(1f), onDay, onMonth) } }
    }
}

/** Drawn rather than built from boxes: a year has 365 of them, and three years are ready while swiping. */
@Composable
private fun SmallMonth(month: LocalDate, totals: Map<LocalDate, com.bookwatch.shared.pay.DayTotals>, picked: String?, first: Int, modifier: Modifier, onDay: (LocalDate) -> Unit, onMonth: (LocalDate) -> Unit) = Column(modifier) {
    val lead = (month.dayOfWeek.ordinal - first + 7) % 7; val days = month.daysUntil(month.plus(1, DateTimeUnit.MONTH))
    val today = local(System.currentTimeMillis()).date
    val measure = rememberTextMeasurer(80); val colors = MaterialTheme.colorScheme
    val hours = remember(totals) { totals.filterKeys { it.year == month.year && it.monthNumber == month.monthNumber }.values.fold(kotlin.time.Duration.ZERO) { a, t -> a + t.worked } }
    Row(Modifier.fillMaxWidth().clickable { onMonth(month) }.padding(vertical = 3.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(Fmt.monthShort(month), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        if (hours.inWholeMinutes > 0) Text("${hours.inWholeHours} h", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
    }
    val day by rememberUpdatedState(onDay)
    Canvas(
        Modifier.fillMaxWidth().height(132.dp).semantics { contentDescription = "Days of ${Fmt.monthShort(month)}" }.pointerInput(month, first) {
            detectTapGestures { p -> val n = (p.y / (size.height / 6f)).toInt() * 7 + (p.x / (size.width / 7f)).toInt() - lead; if (n in 0 until days) day(month.plus(n, DateTimeUnit.DAY)) }
        },
    ) {
        val w = size.width / 7; val h = size.height / 6; val gap = 1.dp.toPx(); val bar = 3.dp.toPx()
        repeat(days) { n ->
            val d = month.plus(n, DateTimeUnit.DAY); val t = totals[d]?.takeIf { it.worked.inWholeSeconds > 0 }
            val at = Offset((lead + n) % 7 * w + gap / 2, (lead + n) / 7 * h + gap / 2); val box = Size(w - gap, h - gap)
            drawRect(if (d.toString() == picked) colors.primary.copy(alpha = 0.35f) else colors.surfaceContainerHigh, at, box)
            val text = measure.measure("${d.dayOfMonth}", TextStyle(if (t != null) colors.onSurface else colors.onSurfaceVariant, 10.dp.toSp(), if (t != null) FontWeight.Bold else FontWeight.Normal))
            drawText(text, topLeft = Offset(at.x + (box.width - text.size.width) / 2, at.y + (box.height - bar - text.size.height) / 2))
            if (t != null) {
                val parts = listOf(t.unbilled to StatusColors.Unbilled, t.invoiced to StatusColors.Invoiced, t.paid to StatusColors.Paid).filter { it.first.inWholeSeconds > 0 }; val sum = parts.sumOf { it.first.inWholeSeconds }.toFloat(); var x = at.x
                parts.forEach { (part, color) -> val wide = box.width * part.inWholeSeconds / sum; drawRect(color, Offset(x, at.y + box.height - bar), Size(wide, bar)); x += wide }
            }
            if (d == today) drawRect(colors.primary, at, box, style = Stroke(1.5.dp.toPx()))
        }
    }
}

/** One entry, new or old. A finished one always has an end; a running one keeps running. */
@Composable
fun EditTime(id: String?, company: String, on: String? = null) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm()
    val k = rememberChoices(company)
    val loaded = once(id) { c ->
        val e = id?.let { c.store.get(Tables.timeEntry, it) } ?: Tables.timeEntry.new(company) {
            memberId = c.store.link(company)?.memberId
            mileageUnit = Units.of(c.store.get(Tables.company, company)).distance
            val d = on?.let(LocalDate::parse) ?: local(System.currentTimeMillis()).date
            startAt = d.atTime(LocalTime(8, 0)).toInstant(zone).toEpochMilliseconds(); endAt = d.atTime(LocalTime(16, 0)).toInstant(zone).toEpochMilliseconds()
        }
        val invoice = c.store.get(Tables.document, e.invoiceId)
        Triple(e, c.time.pauses(e.id), invoice)
    }
    if (k == null || loaded == null) return Loading()
    val (e, saved, invoice) = loaded
    val rules = once(company) { it.store.link(company)?.accessRules() } ?: return Loading()
    if (invoice != null) return com.bookwatch.app.ui.kit.PlainPage("Time") { pad ->
        Column(Modifier.padding(pad).padding(16.dp)) {
            Text("${day(local(e.startAt).date.toString())}, ${clock(e.startAt)} – ${e.endAt?.let(::clock)}"); Note(e.note)
            Note("This time is on invoice ${invoice.number}, so it can't change any more.", Modifier.padding(vertical = 8.dp))
            com.bookwatch.app.ui.kit.BigButton("Open ${invoice.number}") { nav.replace { DocPage(invoice.id) } }
        }
    }
    val before = remember { listOf(e.partyId, e.workOrderId, e.projectId, e.taskId) }
    // Time always goes on a work order; what was recorded before that may stay as it is.
    val loose = id != null && before[1] == null
    var pauses by remember { mutableStateOf(saved) }
    val gone = remember { mutableListOf<TimePause>() }
    form.changes
    val start = local(e.startAt); val end = e.endAt?.let(::local)
    fun ms(d: LocalDate, t: LocalTime) = d.atTime(t).toInstant(zone).toEpochMilliseconds()
    // Both are set together: an end earlier in the day than the start is the next morning.
    fun set(d: LocalDate, a: LocalTime, b: LocalTime?) { e.startAt = ms(d, a); if (b != null) e.endAt = ms(if (b < a) d.plus(1, DateTimeUnit.DAY) else d, b); form.touched() }
    val length = ((e.endAt ?: System.currentTimeMillis()) - e.startAt).coerceAtLeast(0)
    val tooLong = e.endAt != null && e.breakMinutes * 60_000 > length
    FormPage(
        if (id == null) "Add time" else if (e.endAt == null) "Running" else "Time", form, ready = !tooLong && (loose || e.workOrderId != null) && !(e.endAt == null && e.startAt > System.currentTimeMillis()),
        onSave = {
            core.act({ overlap: Boolean -> nav.back(); if (overlap) core.say("Saved. It overlaps other time of the same person.") }) {
                core.store.tx {
                    if (id == null || before != listOf(e.partyId, e.workOrderId, e.projectId, e.taskId)) core.time.assign(e, e.partyId, e.workOrderId, e.projectId)
                    // Breaks outside the new times don't count any more.
                    gone.forEach { core.store.delete(it) }
                    core.time.save(e)
                    core.time.overlaps(e)
                }
            }
        },
        onDelete = if (id == null) null else ({ core.act({ nav.back() }) { core.time.delete(core.store.get(Tables.timeEntry, id) ?: throw BookException("It's gone already.")) } }), deleteText = "The hours are removed on every device.",
    ) {
        DateBox("Date", start.date, { set(it, start.time, end?.time) }, Modifier.fillMaxWidth())
        Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            TimeBox("Start", start.time, { set(start.date, it, end?.time) }, Modifier.weight(1f))
            if (end != null) TimeBox("End", end.time, { set(start.date, start.time, it) }, Modifier.weight(1f))
            DurationBox("Break", e.breakMinutes.toInt(), { e.breakMinutes = it.toLong(); form.touched() }, Modifier.weight(1f))
        }
        if (tooLong) Note("The break is longer than the time worked.", error = true)
        else if (start.date.daysUntil(end?.date ?: start.date) == 1) Note("Ends the next day.")
        pauses.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Note("Break ${clock(p.startAt)} – ${p.endAt?.let(::clock) ?: "now"}", Modifier.weight(1f))
                IconButton({ gone += p; pauses = pauses - p; form.touched() }) { Icon(Icons.Filled.Close, "Remove break") }
            }
        }
        form.OrderAndTask(k, e::workOrderId, e::taskId, none = if (loose) "No work order" else null, onChange = { o -> if (o != null) { e.partyId = o.partyId; e.projectId = o.projectId } })
        // A work order brings its own customer and project.
        if (e.workOrderId == null && loose) form.Pick("Customer", k.customers, e::partyId, was = k.was(Tables.party, e.partyId), onAdd = if (rules.edit(Area.Contacts)) ({ e.partyId = k.addParty(it) }) else null)
        if (e.workOrderId == null && loose) form.Pick("Project", k.projects, e::projectId, was = k.was(Tables.project, e.projectId), onAdd = if (rules.edit(Area.Projects)) ({ e.projectId = k.addProject(it, e.partyId) }) else null)
        if (rules.edit(Area.Time) && k.members.size > 1) form.Pick("Who", k.members, e::memberId, none = null, was = k.was(Tables.member, e.memberId))
        form.Text("What was done", e::note, lines = 2)
        Side {
            form.Number("${Units.many(e.mileageUnit).replaceFirstChar(Char::uppercase)} driven", 1, e::mileageTenths, Modifier.weight(1f))
            if (rules.view(Area.Sales)) form.Check("To be billed", e::billable, Modifier.weight(1f))
        }
        if (e.mirrorCompany.isNotBlank()) Note("A copy of time worked for ${e.mirrorCompany}.")
        if (id != null) FilesSection("time_entry", id, company, e.projectId)
        Section("") { Note("Rate: ${e.rateCents?.let { LocalCompanies.current.cash(company, it) + " an hour" } ?: "taken from the group, work order, customer or company"}") }
    }
}
