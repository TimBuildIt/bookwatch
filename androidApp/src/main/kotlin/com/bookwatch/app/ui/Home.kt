package com.bookwatch.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.bookwatch.app.Core
import com.bookwatch.app.MainActivity
import com.bookwatch.app.ui.kit.BarColors
import com.bookwatch.app.ui.kit.BigButton
import com.bookwatch.app.ui.kit.Form
import com.bookwatch.app.ui.kit.FormPage
import com.bookwatch.app.ui.kit.ListRow
import com.bookwatch.app.ui.kit.LocalCore
import com.bookwatch.app.ui.kit.LocalNav
import com.bookwatch.app.ui.kit.Nav
import com.bookwatch.app.ui.kit.Note
import com.bookwatch.app.ui.kit.Pick
import com.bookwatch.app.ui.kit.Section
import com.bookwatch.app.ui.kit.TimeBox
import com.bookwatch.app.ui.kit.load
import com.bookwatch.app.ui.kit.rememberForm
import com.bookwatch.app.ui.kit.rememberPeriodFling
import com.bookwatch.app.ui.theme.ChristmasLights
import com.bookwatch.app.ui.theme.Holiday
import com.bookwatch.app.ui.theme.LocalHoliday
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.DocKind
import com.bookwatch.shared.domain.Reminder
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.links
import com.bookwatch.shared.time.formatHm
import com.bookwatch.shared.time.formatHms
import kotlinx.coroutines.delay
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.milliseconds

/** What this person may see in at least one company, so pages they can't use don't show. */
class Rights(private val levels: Set<Pair<Area, Boolean>>, private val own: Set<Area>) {
    fun view(a: Area) = (a to false) in levels
    fun edit(a: Area) = (a to true) in levels
    fun own(a: Area) = a in own
}

@Composable
fun rememberRights(): Rights {
    val r by load("_link", "company") { c ->
        val all = c.store.links().map { it.accessRules() }
        Rights(Area.entries.flatMap { a -> listOf(false, true).filter { e -> all.any { if (e) it.edit(a) else it.view(a) } }.map { a to it } }.toSet(), Area.entries.filter { a -> all.any { it.own(a) } }.toSet())
    }
    return r ?: remember { Rights(emptySet(), emptySet()) }
}

private class TabItem(val label: String, val icon: ImageVector, val content: @Composable () -> Unit)

@Composable
fun Shell() {
    val core = LocalCore.current; val nav = LocalNav.current; val rights = rememberRights()
    val tabs = listOfNotNull(
        TabItem("Home", Icons.Filled.Home) { HomeTab(rights) },
        if (rights.own(Area.Time)) TabItem("Time", Icons.Filled.Schedule) { TimeTab(rights) } else null,
        if (rights.view(Area.Work) || rights.view(Area.Sales)) TabItem("Jobs", Icons.Filled.Assignment) { JobsTab(rights) } else null,
        if (rights.view(Area.Money)) TabItem("Money", Icons.Filled.AccountBalance) { MoneyTab(rights) } else null,
        TabItem("More", Icons.Filled.Menu) { MoreTab(rights) },
    )
    val now = nav.tab.coerceIn(0, tabs.lastIndex)
    val syncing by core.syncer.running.collectAsStateWithLifecycle()
    val servers by load("_link") { it.store.connections().isNotEmpty() }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(if (now == 0) "BookWatch" else tabs[now].label) }, colors = BarColors(),
                    actions = { TimerButton(rights.own(Area.Time)); if (servers == true) IconButton({ core.syncer.now(tell = true) }, enabled = !syncing) { Icon(Icons.Filled.Sync, if (syncing) "Syncing" else "Sync now", tint = if (syncing) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface) } },
                )
                if (LocalHoliday.current == Holiday.Christmas) ChristmasLights()
            }
        },
        bottomBar = { NavigationBar { tabs.forEachIndexed { i, t -> NavigationBarItem(i == now, { nav.tab = i }, { Icon(t.icon, null) }, label = { Text(t.label) }) } } },
    ) { pad -> Column(Modifier.padding(pad).fillMaxSize()) { tabs[now].content() } }
}

/** The time worked on the running entry, counting while it is on the screen. */
@Composable
fun rememberNow(every: Long = 1_000): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { now = System.currentTimeMillis(); delay(every) } } }
    return now
}

class RunningNow(val entry: TimeEntry, val paused: Boolean, val offBefore: Long, val pauseStart: Long?, val work: String, val about: String) {
    fun worked(now: Long) = ((pauseStart ?: now) - entry.startAt - offBefore).coerceAtLeast(0).milliseconds
}
fun runningNow(c: Core): RunningNow? = c.time.running()?.let { e ->
    val p = c.time.pauses(e.id); val open = p.firstOrNull { it.endAt == null }
    val d = c.store.get(Tables.document, e.workOrderId); val party = c.store.get(Tables.party, d?.partyId ?: e.partyId)?.name; val firm = c.store.get(Tables.company, e.companyId)?.name
    RunningNow(e, open != null, p.sumOf { (it.endAt ?: it.startAt) - it.startAt } + e.breakMinutes * 60_000, open?.startAt, listOfNotNull(title(d, party) ?: party, firm).joinToString(" · "), d?.title?.ifBlank { null } ?: party ?: e.note.ifBlank { null } ?: firm.orEmpty())
}

@Composable
private fun RowScope.TimerButton(own: Boolean) {
    val core = LocalCore.current; val nav = LocalNav.current
    val run by load("time_entry", "time_pause", "document", "party") { c -> listOf(runningNow(c)) }
    if (!own || run == null) return
    val r = run!![0]
    if (r == null) { IconButton({ punchIn(nav) }) { Icon(Icons.Filled.PlayArrow, "Punch in", tint = MaterialTheme.colorScheme.primary) }; return }
    val color = if (r.paused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    Column(Modifier.widthIn(max = 150.dp).clickable { nav.open { EditTime(r.entry.id, r.entry.companyId) } }.padding(horizontal = 6.dp, vertical = 4.dp), horizontalAlignment = Alignment.End) {
        Text(r.worked(rememberNow()).formatHms(), color = color, fontWeight = FontWeight.Bold, maxLines = 1)
        Text((if (r.paused) "Break · " else "") + r.about, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
    IconButton({ core.act { core.time.pauseOrResume() } }, Modifier.size(40.dp)) { Icon(if (r.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (r.paused) "Resume" else "Break", tint = MaterialTheme.colorScheme.secondary) }
    IconButton({ core.act { core.time.punchOut() } }, Modifier.size(40.dp)) { Icon(Icons.Filled.Stop, "Punch out", tint = MaterialTheme.colorScheme.error) }
}

@Composable
private fun HomeTab(rights: Rights) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current
    val run by load("time_entry", "time_pause", "document", "party", query = ::runningNow)
    val due by load("document", "asset", "asset_event", "service_plan", "item", "receipt", "txn", "line", "stock_move", "company") { it.reminders.all(it.companies()) }
    val orders by load("document", "party") { c -> c.store.of(Tables.document, c.companies(), "type = 'work_order' AND status NOT IN ('invoiced', 'cancelled')", order = "scheduled_on IS NULL, scheduled_on, number").map { it to c.store.get(Tables.party, it.partyId)?.name.orEmpty() } }
    val trouble by load("_link") { c -> c.store.links().firstOrNull { it.problem.isNotEmpty() }?.problem }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        trouble?.let { Section("") { Note("Not synced: $it Everything is saved on this phone and is sent when it works again.", error = true) } }
        if (rights.own(Area.Time)) run.let { r ->
            if (r != null) Section(r.work) {
                Text(r.worked(rememberNow()).formatHms(), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Note("Since ${clock(r.entry.startAt)}" + if (r.paused) " · on a break" else "")
                Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                    val edit = { nav.open { EditTime(r.entry.id, r.entry.companyId) } }
                    SignButton(if (r.paused) "Resume" else "Break", if (r.paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary, if (r.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause) { core.act { core.time.pauseOrResume() } }
                    SignButton("Punch out", MaterialTheme.colorScheme.error, Icons.Filled.Stop) { core.act { core.time.punchOut() } }
                    SignButton("Punch out and edit", MaterialTheme.colorScheme.tertiary, Icons.Filled.Stop, Icons.Filled.Edit) { core.act({ _: Any? -> edit() }) { core.time.punchOut() } }
                    BigButton("Details") { edit() }
                }
            }
        }
        Section("") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val green = MaterialTheme.colorScheme.primary; val blue = MaterialTheme.colorScheme.secondary; val orange = MaterialTheme.colorScheme.tertiary
                if (run == null && rights.own(Area.Time)) BigButton("Punch in", green) { punchIn(nav) }
                if (rights.edit(Area.Sales)) { BigButton("New invoice", blue) { newInvoice(nav) }; BigButton("New quote", blue) { newDoc(nav, DocType.QUOTE) } }
                if (rights.edit(Area.Work)) BigButton("New work order", blue) { newDoc(nav, DocType.WORK_ORDER) }
                if (rights.edit(Area.Money)) BigButton("Add expense", orange) { newTxn(nav, "expense") }
                if (rights.own(Area.Purchasing)) BigButton("Add receipt", orange) { nav.open { ReceiptsPage() } }
                if (rights.edit(Area.Assets)) BigButton("Add fuel", orange) { addFuel(core, nav) }
            }
        }
        if (rights.own(Area.Time)) Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
            SwipeTotals(PeriodKind.Day, Modifier.weight(1f)); SwipeTotals(PeriodKind.Week, Modifier.weight(1f)); SwipeTotals(PeriodKind.Year, Modifier.weight(1f))
        }
        due.orEmpty().takeIf { it.isNotEmpty() }?.let { list ->
            var all by rememberSaveable { mutableStateOf(false) }
            Section("To do and coming up") {
                // Short, so the statistics below stay in reach.
                (if (all) list else list.take(FEW)).forEachIndexed { i, r ->
                    if (i > 0) HorizontalDivider()
                    ListRow(r.title, co.with(r.companyId, r.detail), if (r.overdue) "Late" else "", edge = if (r.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary, endColor = MaterialTheme.colorScheme.error, modifier = Modifier.clickable { openRow(nav, r) })
                }
                if (list.size > FEW) TextButton({ all = !all }) { Text(if (all) "Show fewer" else "Show all ${list.size}") }
            }
        }
        if (rights.view(Area.Money)) Statistics()
        if (rights.view(Area.Work)) Section("Open work orders") {
            orders.orEmpty().take(20).forEachIndexed { i, (d, party) ->
                if (i > 0) HorizontalDivider()
                ListRow(d.title.ifBlank { title(d)!! }, co.with(d.companyId, party, d.number, d.scheduledOn?.let { "planned ${day(it)}" }), "", DocKind.WorkOrder.statusLabel(d.status), statusColor(d.status), modifier = Modifier.clickable { nav.open { DocPage(d.id) } })
            }
            if (orders?.isEmpty() == true) Note("None. Start one with “New work order”.")
        }
    }
}

private const val FEW = 5

/** A button with symbols instead of words, like the ones in the timer's notification. */
@Composable
private fun SignButton(label: String, color: Color, vararg signs: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) =
    androidx.compose.material3.Button(onClick, shape = MaterialTheme.shapes.small, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp)) { signs.forEachIndexed { i, s -> Icon(s, if (i == 0) label else null) } }

fun openRow(nav: Nav, r: Reminder) = when (r.table) {
    "document" -> nav.open { DocPage(r.id) }
    "asset" -> nav.open { AssetPage(r.id) }
    "receipt" -> nav.open { ReceiptsPage() }
    "item" -> nav.open { ItemPage(r.id, r.companyId) }
    "project" -> nav.open { ProjectPage(r.id) }
    else -> Unit
}

enum class PeriodKind { Day, Week, Month, Year }

/** The [n]th period before (negative) or after this one, as its first day and the day after its last. */
fun periodAt(core: Core, kind: PeriodKind, n: Int): Pair<LocalDate, LocalDate> {
    val today = local(System.currentTimeMillis()).date
    return when (kind) {
        PeriodKind.Day -> today.plus(n, DateTimeUnit.DAY).let { it to it.plus(1, DateTimeUnit.DAY) }
        PeriodKind.Week -> core.periods.weekStart(today).plus(n * 7, DateTimeUnit.DAY).let { it to it.plus(7, DateTimeUnit.DAY) }
        PeriodKind.Month -> LocalDate(today.year, today.month, 1).plus(n, DateTimeUnit.MONTH).let { it to it.plus(1, DateTimeUnit.MONTH) }
        PeriodKind.Year -> LocalDate(today.year + n, 1, 1).let { it to LocalDate(it.year + 1, 1, 1) }
    }
}
fun periodTitle(kind: PeriodKind, from: LocalDate, to: LocalDate) = when (kind) {
    PeriodKind.Day -> Fmt.dayShort(from)
    PeriodKind.Week -> "${Fmt.dayShort(from).substringAfter(", ")} – ${Fmt.dayShort(to.minus(1, DateTimeUnit.DAY)).substringAfter(", ")}"
    PeriodKind.Month -> Fmt.monthYear(from)
    PeriodKind.Year -> "${from.year}"
}

/** Hours of a period; swiping sideways goes back through earlier ones. */
@Composable
private fun SwipeTotals(kind: PeriodKind, modifier: Modifier) {
    val core = LocalCore.current; val co = LocalCompanies.current
    val pages = if (kind == PeriodKind.Year) 30 else 1500
    val pager = rememberPagerState(pages - 1) { pages }
    HorizontalPager(pager, modifier, flingBehavior = rememberPeriodFling(pager, 0)) { page ->
        val n = page - pages + 1
        val (from, to) = periodAt(core, kind, n)
        val total by load("time_entry", "time_pause", "document", key = from) { c -> c.time.timesheet(c.companies(), from, to, c.periods).totals(from, to) }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp)) {
                Text(total?.worked?.formatHm() ?: "…", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                Note(if (n == 0) when (kind) { PeriodKind.Day -> "Today"; PeriodKind.Week -> "This week"; else -> "This year" } else periodTitle(kind, from, to))
                Note(total?.amountCents?.let(co::cash) ?: " ")
            }
        }
    }
}

fun punchIn(nav: Nav, order: String? = null, company: String? = null) {
    if (company != null) nav.open { PunchIn(company, order) } else nav.forCompany(Area.Time, own = true) { c -> nav.open { PunchIn(c, null) } }
}

@Composable
private fun PunchIn(company: String, order: String?) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm(); val activity = LocalContext.current as? MainActivity
    val k = rememberChoices(company) ?: return
    val e = remember { Tables.timeEntry.new(company) { startAt = System.currentTimeMillis(); workOrderId = order; partyId = k.orders.firstOrNull { it.id == order }?.partyId } }
    val contacts = mayAdd(company, Area.Contacts)
    FormPage("Punch in", form, saveLabel = "Start", onSave = {
        core.act({ nav.back(); if (core.settings.now.timerNotification) activity?.wantNotifications() }) { core.time.punchIn(company, e.partyId, e.workOrderId, e.projectId, e.startAt.coerceAtMost(System.currentTimeMillis())) }
    }) {
        form.Pick("Work order", k.orderOptions, e::workOrderId, none = "No work order", onChange = { id -> k.orders.firstOrNull { it.id == id }?.let { e.partyId = it.partyId } })
        form.Pick("Customer", k.customers, e::partyId, was = k.was(Tables.party, e.partyId), onAdd = if (contacts) ({ e.partyId = k.addParty(it) }) else null, onChange = { e.workOrderId = null })
        form.changes
        TimeBox("Started at", local(e.startAt).time, { t ->
            val today = local(System.currentTimeMillis()).date
            val at = today.atTime(t).toInstant(zone).toEpochMilliseconds()
            // Later than now can only mean yesterday evening.
            e.startAt = if (at > System.currentTimeMillis() + 60_000) today.minus(1, DateTimeUnit.DAY).atTime(t).toInstant(zone).toEpochMilliseconds() else at
            form.touched()
        }, Modifier.fillMaxWidth())
        if (k.orders.isEmpty()) Note("Punching in on a work order puts the hours on its invoice by themselves.", Modifier.padding(top = 8.dp))
    }
}
