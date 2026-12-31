package com.bookwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bookwatch.app.Core
import com.bookwatch.app.ui.kit.Form
import com.bookwatch.app.ui.kit.LocalCore
import com.bookwatch.app.ui.kit.Pick
import com.bookwatch.app.ui.kit.Note
import com.bookwatch.app.ui.kit.PickerOption
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.domain.label
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.money.formatMoney
import com.bookwatch.shared.schema.Asset
import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Entity
import com.bookwatch.shared.schema.Item
import com.bookwatch.shared.schema.Party
import com.bookwatch.shared.schema.TableDef
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.Task
import com.bookwatch.shared.schema.TaxRate
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import androidx.compose.runtime.remember
import kotlin.reflect.KMutableProperty0
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The companies on this phone, for names and currencies. */
class Companies(val list: List<Company>) {
    private val byId = list.associateBy { it.id }
    val several get() = list.size > 1
    val ids get() = list.map { it.id }
    fun name(id: String) = byId[id]?.name?.ifBlank { null } ?: "Company"
    fun cash(id: String, cents: Long) = formatMoney(cents, byId[id]?.currency ?: "$")
    fun sign(id: String) = byId[id]?.currency ?: "$"
    fun units(id: String) = Units.of(byId[id])
    /** For sums over companies. */
    fun cash(cents: Long) = formatMoney(cents, list.map { it.currency }.distinct().singleOrNull() ?: "$")
    /** [text] with the company's name after it, when there is more than one. */
    fun with(id: String, vararg text: String?) = (text.toList() + if (several) name(id) else null).filter { !it.isNullOrBlank() }.joinToString(" · ")
}
val LocalCompanies = staticCompositionLocalOf { Companies(emptyList()) }

/** Read once: for something being edited, which shouldn't change under the person's hands. */
@Composable
fun <R> once(key: Any?, query: (Core) -> R): R? {
    val core = LocalCore.current
    return produceState<R?>(null, key) { value = withContext(Dispatchers.IO) { runCatching { query(core) }.onFailure { core.say(Core.friendly(it)) }.getOrNull() } }.value
}

fun day(iso: String?): String = iso?.let { runCatching { Fmt.date(LocalDate.parse(it)) }.getOrNull() }.orEmpty()
val zone: TimeZone get() = TimeZone.currentSystemDefault()
fun local(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone)
fun clock(ms: Long) = Fmt.time(local(ms).time)
fun title(d: Document?, party: String? = null) = d?.label(party)

/** What the pickers of a form offer: this company's own things, without archived ones. */
class Choices(private val store: Store, val company: String, private val documents: Documents) {
    private fun <E : Entity> live(t: TableDef<E>) = store.of(t, listOf(company)).filter { it.values["archived"] != 1L }
    var parties: List<Party> = live(Tables.party).sortedBy { it.name.lowercase() }
    /** Everyone can be picked for everything; those who already are a customer (or supplier) come first. */
    val customers get() = parties.sortedBy { !it.isCustomer }.map { PickerOption(it.id, it.name) }
    val suppliers get() = parties.sortedBy { !it.isSupplier }.map { PickerOption(it.id, it.name) }
    fun name(party: String?) = parties.firstOrNull { it.id == party }?.name ?: was(Tables.party, party)
    val anyone get() = parties.map { PickerOption(it.id, it.name) }
    var orders: List<Document> = store.of(Tables.document, listOf(company), "type = '${DocType.WORK_ORDER}' AND status NOT IN ('invoiced', 'cancelled', 'done')", order = "number DESC")
    val orderOptions get() = orders.map { o -> PickerOption(o.id, o.label(name(o.partyId))) }
    /** Whether this person may start work orders and split them into tasks. */
    val mayOrder = store.link(company)?.accessRules()?.edit(Area.Work) == true
    private var tasks: List<Task> = store.of(Tables.task, listOf(company)).sortedBy { it.position }
    fun tasksOf(order: String?, but: String? = null) = tasks.filter { it.documentId == order && (!it.done || it.id == but) }.map { PickerOption(it.id, it.name) }
    /** Work orders started from a picker here: they may still need a customer. */
    val started = mutableListOf<Document>()
    var projects = named(Tables.project)
    val accounts = named(Tables.moneyAccount)
    var categories = live(Tables.category).sortedBy { it.name.lowercase() }
    var assets: List<Asset> = live(Tables.asset).sortedBy { it.name.lowercase() }
    val assetOptions get() = assetsFor(null)
    /** Vehicles and assets with the ones of [owner] first, then ours, then everybody else's. */
    fun assetsFor(owner: String?) = assets.sortedBy { if (it.partyId != null && it.partyId == owner) 0 else if (it.partyId == null) 1 else 2 }
        .map { a -> PickerOption(a.id, listOfNotNull(a.name, a.plate.takeIf { it.isNotBlank() && it !in a.name }, name(a.partyId)).joinToString(" · ")) }
    var items: List<Item> = live(Tables.item).sortedBy { it.name.lowercase() }
    val itemOptions get() = items.map { PickerOption(it.id, listOf(it.name, it.size, it.partNumber).filter(String::isNotBlank).joinToString(" · ")) }
    val rates = named(Tables.rate)
    val taxes = named(Tables.taxRate)
    fun taxRate(id: String?): TaxRate? = store.get(Tables.taxRate, id)
    val members = store.of(Tables.member, listOf(company), "active = 1").map { PickerOption(it.id, it.name) }
    val own: Company? = store.get(Tables.company, company)
    val distance = Units.of(own).distance
    val units = Units.offered(store, company)
    fun categoryOptions(income: Boolean) = categories.filter { it.income == income }.map { PickerOption(it.id, it.name) }

    private fun <E : Entity> named(t: TableDef<E>) = live(t).map { PickerOption(it.id, it.values["name"] as? String ?: "") }.sortedBy { it.label.lowercase() }

    /** The name of something that is archived or deleted by now, so it still shows where it was used. */
    fun was(t: TableDef<*>, id: String?): String? = store.get(t, id)?.let { if (it is Document) it.label(null) else it.values["name"] as? String }

    // Adding from inside a picker, by name alone; the rest can be filled in later.
    fun addAsset(name: String, owner: String?): String = Tables.asset.new(company) { this.name = name.trim(); partyId = owner; meterUnit = Units.of(own).distance }.let { store.save(it); assets = assets + it; it.id }
    fun addItem(name: String, part: String, cost: Long): String = Tables.item.new(company) { this.name = name.trim(); partNumber = part; costPrice = cost; unit = "ea" }.let { store.save(it); items = items + it; it.id }
    fun addParty(name: String): String = Tables.party.new(company) { this.name = name.trim() }.let { store.save(it); parties = parties + it; it.id }
    fun addOrder(title: String): String = documents.new(company, DocType.WORK_ORDER) { this.title = title.trim() }.let { documents.save(it, emptyList()); orders = listOf(it) + orders; started += it; it.id }
    fun setCustomer(order: Document, party: String?) { order.partyId = party; documents.setTax(order, documents.usualTax(company, party)); documents.save(order, emptyList()) }
    fun addTask(order: String, name: String): String = documents.addTask(store.get(Tables.document, order)!!, name).also { t -> if (tasks.none { it.id == t.id }) tasks = tasks + t }.id
    fun addProject(name: String, party: String?): String = Tables.project.new(company) { this.name = name.trim(); partyId = party }.let { store.save(it); projects = projects + PickerOption(it.id, it.name); it.id }
    fun addCategory(name: String, income: Boolean): String = Tables.category.new(company) { this.name = name.trim(); this.income = income }.let { store.save(it); categories = categories + it; it.id }
}

@Composable
fun rememberChoices(company: String): Choices? = once(company) { Choices(it.store, company, it.documents) }

/** The work order and the task on it. Both can be started from the picker by typing a new name. */
@Composable
fun Form.OrderAndTask(k: Choices, order: KMutableProperty0<String?>, task: KMutableProperty0<String?>, none: String? = "None", onChange: (Document?) -> Unit = {}) {
    val core = LocalCore.current
    changes
    fun picked(id: String?) { task.set(null); onChange(k.orders.firstOrNull { it.id == id }) }
    Pick("Work order", k.orderOptions, order, none = none, was = k.was(Tables.document, order.get()), onAdd = if (k.mayOrder) ({ name -> runCatching { k.addOrder(name) }.onSuccess { order.set(it); picked(it) }.onFailure { core.say(Core.friendly(it)) } }) else null, onChange = ::picked)
    val new = k.started.firstOrNull { it.id == order.get() }
    if (new != null) Pick("Customer of the new work order", k.customers, remember(new) { object { var v: String? get() = new.partyId; set(x) { k.setCustomer(new, x) } } }::v, onAdd = { k.setCustomer(new, k.addParty(it)) }, onChange = { onChange(new) })
    val id = order.get() ?: return
    val tasks = k.tasksOf(id, task.get())
    if (tasks.isNotEmpty() || k.mayOrder) Pick("Group", tasks, task, none = "No group", was = k.was(Tables.task, task.get()), onAdd = if (k.mayOrder) ({ name -> task.set(k.addTask(id, name)) }) else null)
}

@Composable
fun mayAdd(company: String, area: Area) = LocalCore.current.let { core -> once(company to area) { core.can(company, area) } == true }

/** Solid colors for states, the same meaning everywhere: red needs something, yellow waits, green is done. */
fun statusColor(status: String): Color = when (status) {
    "open", "sent", "ordered" -> Color(0xFF1E88E5)
    "in_progress", "partial", "review" -> Color(0xFFFB8C00)
    "done" -> Color(0xFFE53935)
    "invoiced" -> Color(0xFFFDD835)
    "paid", "accepted", "received", "active" -> Color(0xFF43A047)
    else -> Color(0xFF9E9E9E)
}

class Tile(val value: String, val label: String, val warn: Boolean = false)

@Composable
fun Tiles(vararg tiles: Tile?, modifier: Modifier = Modifier) = FlowRow(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
    val small = tiles.any { it != null && it.value.length > 9 }
    tiles.filterNotNull().forEach { t ->
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.weight(1f).fillMaxRowHeight().widthIn(min = 104.dp)) {
            Column(Modifier.padding(10.dp)) { Text(t.value, style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, color = if (t.warn) MaterialTheme.colorScheme.error else Color.Unspecified); Note(t.label) }
        }
    }
}

/** Tabs across the top; swiping sideways moves between them too. */
@Composable
fun TabbedPages(titles: List<String>, start: Int = 0, modifier: Modifier = Modifier, page: @Composable (Int) -> Unit) {
    val pager = rememberPagerState(start.coerceIn(0, titles.lastIndex)) { titles.size }
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxSize()) {
        if (titles.size > 1) PrimaryScrollableTabRow(pager.currentPage, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer), edgePadding = 0.dp, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            titles.forEachIndexed { i, t -> Tab(pager.currentPage == i, { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(t) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HorizontalPager(pager, Modifier.weight(1f)) { Box(Modifier.fillMaxSize()) { page(it) } }
    }
}

@Composable
fun Line2(left: String, right: String, bold: Boolean = false) = Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
    Text(left, Modifier.weight(1f), fontWeight = if (bold) FontWeight.Bold else null); Text(right, fontWeight = if (bold) FontWeight.Bold else null)
}
