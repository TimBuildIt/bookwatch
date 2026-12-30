package com.bookwatch.app.ui

import com.bookwatch.app.ui.kit.FilterByAny
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.Icons
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalContext
import com.bookwatch.shared.domain.about
import com.bookwatch.shared.domain.VehicleWork
import com.bookwatch.shared.domain.People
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
import com.bookwatch.shared.time.formatHm
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun ListScreen(title: String, content: @Composable () -> Unit) = PlainPage(title) { pad -> Box(Modifier.padding(pad)) { content() } }

// ---- People: customers, suppliers, or both

/** Sends one or several people as a contact file, which phones and mail programs can add to their address book. */
fun shareContacts(core: Core, context: android.content.Context, people: List<Party>) {
    if (people.isEmpty()) return
    core.act({ _: Unit -> context.startActivity(core.reader.openWith(People.fileName(people), "text/x-vcard", People.vcards(people).encodeToByteArray(), true)) }) { }
}

private fun kinds(p: Party) = listOfNotNull(PickerOption("c", "Customer").takeIf { p.isCustomer }, PickerOption("s", "Supplier").takeIf { p.isSupplier })

/** Everyone, with their vehicles, projects and work orders inside: the left side of a row shows its details, the right side what belongs to it. */
@Composable
fun PeoplePage() = ListScreen("People") {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val rights = rememberRights(); val context = LocalContext.current
    class Node(val p: Party, val projects: List<Project>, val orders: List<Document>, val cars: List<Asset>)
    val rows by load("party", "project", "document", "asset") { c ->
        val projects = c.store.of(Tables.project, c.companies()).groupBy { it.partyId }; val orders = c.store.of(Tables.document, c.companies(), "type = 'work_order'", order = "number DESC").groupBy { it.partyId }
        val cars = c.store.of(Tables.asset, c.companies(), "party_id IS NOT NULL", order = "name").groupBy { it.partyId }
        c.store.of(Tables.party, c.companies()).map { Node(it, projects[it.id].orEmpty(), orders[it.id].orEmpty(), cars[it.id].orEmpty()) }
    }
    var details by remember { mutableStateOf(setOf<String>()) }
    var open by remember { mutableStateOf(setOf<String>()) }
    fun Set<String>.flip(id: String) = if (id in this) this - id else this + id
    ListPage(
        rows, "people", "people", { it.p.id }, { n -> listOf(n.p.name, n.p.contact, n.p.phone, n.p.email, n.p.address, n.p.accountNumber) + n.projects.map { it.name } + n.orders.map { "${it.number} ${it.title}" } + n.cars.map { it.about() } },
        listOf(SortBy("Name", false, { it.p.name }) { it.p.name.lowercase() }, SortBy("Newest", true, { day(local(it.p.createdAt).date.toString()) }) { it.p.createdAt }), company = { it.p.companyId },
        filters = listOf(FilterByAny("Customer or supplier", false) { n -> kinds(n.p).ifEmpty { listOf(PickerOption("n", "Neither yet")) } }, FilterBy("Archived", false) { if (it.p.archived) PickerOption("a", "Archived") else PickerOption("n", "In use") }),
        onAdd = if (rights.edit(Area.Contacts)) ({ nav.forCompany(Area.Contacts) { c -> nav.open { PartyPage(null, c) } } }) else null, selectable = true,
        onDelete = if (rights.edit(Area.Contacts)) ({ l -> core.deleteAll(l.map { it.p }) }) else null,
        actions = { l, clear -> IconButton({ shareContacts(core, context, l.map { it.p }); clear() }) { Icon(Icons.Filled.Share, "Share as contacts") } },
        onSide = { n, right -> if (right) open = open.flip(n.p.id) else details = details.flip(n.p.id) }, empty = "Add customers and suppliers with +. Which of the two someone is gets ticked by itself with the first sale or purchase.",
    ) { n ->
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(16.dp, 10.dp, 8.dp, 10.dp)) {
                    Text(n.p.name + if (n.p.archived) " (archived)" else "", fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Note(co.with(n.p.companyId, *kinds(n.p).map { it.label }.toTypedArray(), count(n.cars.size, "vehicle"), count(n.projects.size, "project"), count(n.orders.size, "work order")), Modifier.weight(1f, false)); ExpandArrow(n.p.id in details, Modifier.size(18.dp))
                    }
                }
                ExpandArrow(n.p.id in open, Modifier.padding(end = 12.dp))
            }
            if (n.p.id in details) Column(Modifier.padding(start = 28.dp, end = 16.dp, bottom = 10.dp)) {
                listOf(n.p.contact, n.p.phone, n.p.email, n.p.address, n.p.notes).filter { it.isNotBlank() }.forEach { Text(it) }
                FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
                    if (rights.edit(Area.Contacts)) BigButton("Edit") { nav.open { PartyPage(n.p.id, n.p.companyId) } }
                    if (rights.edit(Area.Sales)) BigButton("Invoice", MaterialTheme.colorScheme.primary) { nav.open { InvoiceBuilder(n.p.companyId, n.p.id, emptySet(), emptySet()) } }
                    if (rights.edit(Area.Assets)) BigButton("Add vehicle", MaterialTheme.colorScheme.tertiary) { nav.open { AssetEdit(null, n.p.companyId, owner = n.p.id) } }
                    BigButton("Share") { shareContacts(core, context, listOf(n.p)) }
                }
            }
            if (n.p.id in open) Column(Modifier.padding(start = 20.dp)) {
                @Composable fun order(o: Document) = ListRow(o.title.ifBlank { title(o)!! }, o.number, "", DocKind.WorkOrder.statusLabel(o.status), statusColor(o.status), modifier = Modifier.clickable { nav.open { DocPage(o.id) } })
                n.cars.forEach { a -> ListRow(a.name, a.about(false), edge = MaterialTheme.colorScheme.tertiary, modifier = Modifier.clickable { nav.open { AssetPage(a.id) } }) }
                n.projects.forEach { p ->
                    val inside = n.orders.filter { it.projectId == p.id }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).clickable { nav.open { ProjectPage(p.id) } }) { ListRow(p.name, count(inside.size, "work order").orEmpty(), edge = MaterialTheme.colorScheme.secondary) }
                        IconButton({ open = open.flip(p.id) }) { ExpandArrow(p.id in open, contentDescription = "Work orders") }
                    }
                    if (p.id in open) Column(Modifier.padding(start = 20.dp)) { inside.forEach { order(it) } }
                }
                n.orders.filter { o -> n.projects.none { it.id == o.projectId } }.forEach { order(it) }
                if (n.projects.isEmpty() && n.orders.isEmpty() && n.cars.isEmpty()) Note("No vehicles, projects or work orders yet.", Modifier.padding(12.dp))
            }
        }
    }
}
private fun count(n: Int, what: String) = if (n == 0) null else "$n $what${if (n == 1) "" else "s"}"

@Composable
fun PartyPage(id: String?, company: String) {
    val rights = rememberRights(); val core = LocalCore.current
    RowPage(Tables.party, id, company, "Person or business", ready = { it.name.isNotBlank() }) { f, p, k ->
        f.Text("Name", p::name, caps = KeyboardCapitalization.Words); f.Text("Contact person", p::contact, caps = KeyboardCapitalization.Words)
        Side { f.Text("Phone", p::phone, Modifier.weight(1f), type = KeyboardType.Phone); f.Text("Email", p::email, Modifier.weight(1f), type = KeyboardType.Email) }
        f.Text("Address", p::address, lines = 2); f.Text("Website", p::website, type = KeyboardType.Uri)
        Side { f.Check("Customer", p::isCustomer, Modifier.weight(1f)); f.Check("Supplier", p::isSupplier, Modifier.weight(1f)) }
        Note("These get ticked by themselves with the first sale or purchase.")
        if (p.isCustomer) { if (rights.view(Area.Sales)) f.Pick("Hourly rate", k.rates, p::rateId, none = "The company's usual", was = k.was(Tables.rate, p.rateId)); f.Check("Pays no sales tax", p::taxExempt); if (rights.view(Area.Sales) && k.taxes.isNotEmpty()) f.Pick("Sales tax", k.taxes, p::taxRateId, none = "The company's usual", was = k.was(Tables.taxRate, p.taxRateId)) }
        if (p.isSupplier) { f.Text("Our account number there", p::accountNumber); if (rights.view(Area.Money)) f.Pick("Usual category", k.categoryOptions(false), p::categoryId, was = k.was(Tables.category, p.categoryId)) }
        f.Optional("Days to pay (empty: as usual)", 0, p::dueDays); f.Text("Notes", p::notes, lines = 2); f.Check("Archived", p::archived)
        if (id != null) FilesSection("party", id, company)
    }
}

// ---- Inventory

fun sellPrice(i: Item) = if (i.markupPercent != 0L) i.costPrice + roundDiv(i.costPrice * i.markupPercent, 100_000) else i.sellPrice

@Composable
fun InventoryPage() = ListScreen("Inventory") {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val rights = rememberRights()
    val sold by load("item_vendor", "party") { c -> val names = c.store.of(Tables.party, c.companies()).associate { it.id to it.name }; c.store.of(Tables.itemVendor, c.companies()).groupBy({ it.itemId }) { PickerOption(it.partyId, names[it.partyId] ?: "?") } }
    val rows by load("item", "line", "document", "txn_split", "stock_move", "_link") { c -> c.companies().flatMap { id -> val s = c.books.stock(id); c.store.of(Tables.item, listOf(id)).map { it to (s[it.id] ?: 0) } } }
    ListPage(
        rows, "items", "items", { it.first.id }, { (i, _) -> listOf(i.name, i.description, i.partNumber, i.barcode, i.size, i.category, i.location) },
        listOf(SortBy("Name", false, { it.first.name }) { it.first.name.lowercase() }, SortBy("In stock", false, { formatQty(it.second) }) { it.second }, SortBy("Price", true, { formatPrice(sellPrice(it.first)) }) { sellPrice(it.first) }, SortBy("Part number", false, { it.first.partNumber }) { it.first.partNumber.ifBlank { "~" } }), company = { it.first.companyId },
        filters = listOf(FilterBy("Group") { r -> r.first.category.takeIf { it.isNotBlank() }?.let { PickerOption(it, it) } }, FilterByAny("Supplier") { r -> sold?.get(r.first.id).orEmpty() }, FilterBy("Stock", false) { (i, q) -> if (!i.trackStock) PickerOption("u", "Not counted") else if (q <= 0) PickerOption("n", "None left") else if (i.minQty > 0 && q < i.minQty) PickerOption("l", "Running low") else PickerOption("o", "In stock") }, FilterBy("Archived", false) { if (it.first.archived) PickerOption("a", "Archived") else PickerOption("n", "In use") }),
        onAdd = if (rights.edit(Area.Inventory)) ({ nav.forCompany(Area.Inventory) { c -> nav.open { ItemPage(null, c) } } }) else null,
        onDelete = if (rights.edit(Area.Inventory)) ({ l -> core.deleteAll(l.map { it.first }) }) else null, onOpen = { nav.open { ItemPage(it.first.id, it.first.companyId) } },
    ) { (i, q) ->
        val low = i.trackStock && i.minQty > 0 && q < i.minQty
        ListRow(listOf(i.name, i.size).filter { it.isNotBlank() }.joinToString(", ") + if (i.archived) " (archived)" else "", co.with(i.companyId, i.partNumber, i.category, i.location), if (i.trackStock) "${formatQty(q)} ${i.unit}" else "", formatPrice(sellPrice(i), co.sign(i.companyId)), if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary, if (low) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified)
    }
}

@Composable
fun ItemPage(id: String?, company: String) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val rights = rememberRights()
    class V(val v: ItemVendor, val name: String)
    val vendors by load("item_vendor", "party", key = id) { c -> if (id == null) emptyList() else c.store.list(Tables.itemVendor, "item_id = ?", listOf(id), "price").map { V(it, c.store.get(Tables.party, it.partyId)?.name ?: "?") } }
    val stock by load("line", "document", "txn_split", "stock_move", key = id) { c -> c.books.stock(company)[id] ?: 0 }
    RowPage(Tables.item, id, company, "Item", ready = { it.name.isNotBlank() }) { f, i, _ ->
        f.Text("Name", i::name); f.Text("Description", i::description, lines = 2)
        Side { f.Text("Our part number", i::partNumber, Modifier.weight(1f), caps = KeyboardCapitalization.Characters); f.Text("Barcode", i::barcode, Modifier.weight(1f), type = KeyboardType.Number) }
        Side { f.Text("Size", i::size, Modifier.weight(1f)); f.Text("Weight", i::weight, Modifier.weight(1f)); f.Text("Unit", i::unit, Modifier.weight(1f), caps = KeyboardCapitalization.None) }
        Side { f.Text("Group", i::category, Modifier.weight(1f)); f.Text("Where it is kept", i::location, Modifier.weight(1f)) }
        Side { f.Number("What it costs us", 4, i::costPrice, Modifier.weight(1f)); f.Number("Markup, %", 3, i::markupPercent, Modifier.weight(1f)) }
        if (i.markupPercent == 0L) f.Number("Sell price", 4, i::sellPrice) else Line2("Sells for", formatPrice(sellPrice(i), co.sign(company)), true)
        f.Check("Taxed", i::taxable); f.Check("Keep count of stock", i::trackStock); if (i.trackStock) f.Number("Remind me below", 3, i::minQty); f.Check("Archived", i::archived)
        if (id == null) return@RowPage
        if (i.trackStock) Section("In stock: ${formatQty(stock ?: 0)} ${i.unit}", action = { if (rights.edit(Area.Inventory)) TextButton({ nav.open { CountPage(id, company, stock ?: 0) } }) { Text("Correct") } }) { Note("Goes up with purchase invoices, goods receipts and receipts, and down with invoices.") }
        Section("Suppliers", action = { if (rights.edit(Area.Inventory)) TextButton({ nav.open { VendorPage(null, id, company) } }) { Text("Add price") } }) {
            vendors.orEmpty().forEach { v -> ListRow(v.name, listOf(v.v.partNumber, day(v.v.lastOn)).filter { it.isNotBlank() }.joinToString(" · "), formatPrice(v.v.price, co.sign(company)), modifier = Modifier.clickable { nav.open { VendorPage(v.v.id, id, company) } }) }
            if (vendors?.isEmpty() == true) Note("What each supplier charges and calls it. Filled in from approved receipts, too.")
        }
        FilesSection("item", id, company)
    }
}

@Composable
private fun VendorPage(id: String?, item: String, company: String) = RowPage(Tables.itemVendor, id, company, "Supplier price", { it.itemId = item; it.lastOn = todayIso() }, { it.partyId.isNotBlank() }) { f, v, k ->
    val pick = remember(v) { object { var id: String? get() = v.partyId.ifBlank { null }; set(x) { v.partyId = x.orEmpty() } } }
    f.Pick("Supplier", k.suppliers, pick::id, none = null, was = k.was(Tables.party, v.partyId), onAdd = { v.partyId = k.addParty(it) })
    f.Text("Their part number", v::partNumber, caps = KeyboardCapitalization.Characters); f.Number("Price each", 4, v::price); f.Day("As of", v::lastOn)
}

@Composable
private fun CountPage(item: String, company: String, had: Long) {
    val m = remember { object { var now: Long? = had } }
    RowPage(Tables.stockMove, null, company, "Count", { it.itemId = item; it.date = todayIso() }, { m.now != null && m.now != had }, save = { c, s -> s.qty = m.now!! - had; c.store.save(s) }) { f, s, _ ->
        f.Number("There are now", 3, { m.now }, { m.now = it }, zero = true); f.Text("Why", s::note)
    }
}

// ---- Vehicles, buildings, tools

private val ASSETS = listOf("vehicle" to "Vehicle", "trailer" to "Trailer", "equipment" to "Equipment", "tool" to "Tool", "property" to "Building or land", "other" to "Other")

fun addFuel(core: Core, nav: Nav) = core.act({ list: List<Asset> ->
    val last = list.firstOrNull { it.id == core.settings.now.vehicle } ?: list.singleOrNull()
    if (last != null) nav.open { EventPage(null, last.id, last.companyId, EventKind.FUEL) } else { if (list.isEmpty()) core.say("Add your vehicle first, with its meter in miles, kilometers or hours."); nav.open { AssetsPage() } }
}) { core.store.of(Tables.asset, core.companies(), "archived = 0 AND meter_unit != ''").filter { core.can(it.companyId, Area.Assets) } }

@Composable
fun AssetsPage() = ListScreen("Vehicles and assets") {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val rights = rememberRights(); val kinds = ASSETS.toMap()
    val names by load("party") { c -> c.store.of(Tables.party, c.companies()).associate { it.id to it.name } }
    val rows by load("asset") { c -> c.store.of(Tables.asset, c.companies()) }
    fun owner(a: Asset) = a.partyId?.let { names?.get(it) ?: "?" }
    ListPage(
        rows, "assets", "vehicles and assets", { it.id }, { listOf(it.name, it.make, it.model, it.year, it.plate, it.serial, it.location, owner(it)) },
        listOf(SortBy("Name", false, { it.name }) { it.name.lowercase() }, SortBy("Owner", false, { owner(it) ?: "Ours" }) { owner(it)?.lowercase() ?: "" }, SortBy("Make", false, { it.make }) { it.make.lowercase() }, SortBy("Bought", true, { day(it.purchasedOn) }) { it.purchasedOn ?: "" }), company = { it.companyId },
        onDelete = if (rights.edit(Area.Assets)) ({ l -> core.deleteAll(l) }) else null,
        filters = listOf(FilterBy("Belongs to") { a -> PickerOption(a.partyId ?: "us", owner(a) ?: "Us") }, FilterBy("Kind", false) { PickerOption(it.category, kinds[it.category] ?: it.category) }, FilterBy("Make") { a -> a.make.takeIf { it.isNotBlank() }?.let { PickerOption(it, it) } }, FilterBy("Gone", false) { if (it.archived) PickerOption("g", "Sold or gone") else PickerOption("n", "In use") }), onAdd = if (rights.edit(Area.Assets)) ({ nav.forCompany(Area.Assets) { c -> nav.open { AssetEdit(null, c) } } }) else null, onOpen = { nav.open { AssetPage(it.id) } }, empty = "Add your vehicles, buildings, equipment and tools with +, and the vehicles of customers you work on.",
    ) { a -> ListRow(a.name + if (a.archived) " (gone)" else "", co.with(a.companyId, a.about(name = false, serial = false), a.location), owner(a).orEmpty(), kinds[a.category] ?: a.category, if (a.archived) null else if (a.partyId != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary) }
}

@Composable
fun AssetEdit(id: String?, company: String, owner: String? = null, usual: String = LocalCompanies.current.units(company).distance) = RowPage(Tables.asset, id, company, "Vehicle or asset", { it.meterUnit = usual; it.partyId = owner }, { it.name.isNotBlank() }) { f, a, k ->
    val vehicle = a.category == "vehicle" || a.category == "trailer"
    f.Text("Name", a::name); f.Pick("Belongs to", k.customers, a::partyId, none = "Us", was = k.was(Tables.party, a.partyId), onAdd = if (mayAdd(company, Area.Contacts)) ({ a.partyId = k.addParty(it) }) else null); f.Choice("Kind", ASSETS, a::category)
    if (a.category != "property") { Side { f.Text("Make", a::make, Modifier.weight(1f)); f.Text("Model", a::model, Modifier.weight(1f)); f.Text("Year", a::year, Modifier.weight(0.7f), type = KeyboardType.Number) }; f.Text(if (vehicle) "VIN" else "Serial number", a::serial, caps = KeyboardCapitalization.Characters) }
    if (vehicle) f.Text("License plate", a::plate, caps = KeyboardCapitalization.Characters)
    f.Text(if (a.category == "property") "Address" else "Where it is", a::location)
    if (a.category != "property") f.Choice("Meter", listOf("" to "None", "mi" to "Miles", "km" to "Kilometers", "hr" to "Hours"), a::meterUnit)
    Side { f.Day("Bought on", a::purchasedOn, Modifier.weight(1f)); f.Money("Bought for", a::priceCents, Modifier.weight(1f)) }
    f.Money("Worth now", a::valueCents); f.Text("Notes", a::notes, lines = 2); f.Check("Sold or gone", a::archived)
}

private fun meter(v: Long?, unit: String) = v?.let { "%,d".format(it / 10) + (if (it % 10 != 0L) ".${it % 10}" else "") + " $unit" }.orEmpty()

@Composable
fun AssetPage(id: String) {
    val nav = LocalNav.current; val co = LocalCompanies.current
    class All(val a: Asset, val events: List<AssetEvent>, val plans: List<ServicePlan>, val economy: Map<String, Long>, val units: Units, val at: Long?, val edit: Boolean, val with: Map<String, String>, val owner: Party?, val work: List<VehicleWork>, val bill: Boolean, val job: Boolean)
    val all by load("asset", "asset_event", "service_plan", "party", "document", "line", key = id) { c ->
        val a = c.store.get(Tables.asset, id)!!; val e = c.books.events(id); val units = Units.of(c.store.get(Tables.company, a.companyId))
        All(a, e, c.store.list(Tables.servicePlan, "asset_id = ?", listOf(id)), Books.economy(e, a.meterUnit, units), units, c.books.vehicles.meter(a, e), c.can(a.companyId, Area.Assets), e.mapNotNull { it.partyId }.distinct().associateWith { c.store.get(Tables.party, it)?.name.orEmpty() },
            c.store.get(Tables.party, a.partyId), c.books.vehicles.work(a), c.can(a.companyId, Area.Sales), c.can(a.companyId, Area.Work))
    }
    val f = all ?: return Loading(); val a = f.a; val c = a.companyId; val unit = a.meterUnit; val today = todayIso(); val per = Books.economyUnit(unit, f.units)
    PlainPage(a.name, actions = { if (f.edit) TextButton({ nav.open { AssetEdit(id, c) } }) { Text("Edit") } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
            f.owner?.let { Text("Belongs to ${it.name}", fontWeight = FontWeight.SemiBold) }
            Note(co.with(c, a.about(name = false), a.location))
            if (f.bill || f.job) Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
                if (f.bill) BigButton("New invoice", MaterialTheme.colorScheme.primary) { nav.open { NewDoc(c, DocType.INVOICE, a) } }
                if (f.job) BigButton("New work order", MaterialTheme.colorScheme.primary) { nav.open { NewDoc(c, DocType.WORK_ORDER, a) } }
            }
            val economy = f.economy.values.toList()
            Tiles(
                f.at?.let { Tile(meter(it, unit), "Meter") }, economy.lastOrNull()?.let { Tile("${it / 10}.${it % 10}", "Last $per") }, if (economy.isEmpty()) null else roundDiv(economy.sum(), economy.size.toLong()).let { Tile("${it / 10}.${it % 10}", "Average $per") },
                Tile(co.cash(c, f.events.filter { it.date.startsWith(today.take(4)) }.sumOf { it.costCents }), "Spent this year"),
                f.work.filter { it.document.type == DocType.INVOICE && it.document.status !in listOf("draft", "cancelled") }.sumOf { it.cents }.takeIf { it != 0L }?.let { Tile(co.cash(c, it), "Invoiced, before tax") }, modifier = Modifier.padding(vertical = 6.dp),
            )
            if (f.work.isNotEmpty()) Section("Invoices and work") {
                f.work.forEachIndexed { i, w ->
                    if (i > 0) HorizontalDivider()
                    val d = w.document; val kind = DocKind.of(d.type)
                    ListRow(d.title.ifBlank { w.lines.joinToString(", ") { it.description.lines().first() }.ifBlank { d.number } }, listOf("${kind.label} ${d.number}", day(d.date), meter(w.meter, unit)).filter { it.isNotBlank() }.joinToString(" · "), if (w.cents != 0L) co.cash(c, w.cents) else "", kind.statusLabel(d.status), statusColor(d.status), modifier = Modifier.clickable { nav.open { DocPage(d.id) } })
                }
            }
            if (f.edit) Section("Add") { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { EventKind.ALL.filter { it != EventKind.FUEL || unit.isNotEmpty() }.forEach { kind -> BigButton(Books.eventLabel(kind), if (kind == EventKind.FUEL) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary) { nav.open { EventPage(null, id, c, kind) } } } } }
            Section("Regular service", action = { if (f.edit) TextButton({ nav.open { PlanPage(null, a) } }) { Text("Add") } }) {
                f.plans.forEach { p ->
                    val (on, at) = Reminders.nextService(p); val late = on != null && on < today || at != null && (f.at ?: 0) >= at
                    ListRow(p.name, listOfNotNull(p.everyMeter.takeIf { it > 0 }?.let { "every ${meter(it, unit)}" }, p.everyMonths.takeIf { it > 0 }?.let { "every $it months" }).joinToString(" or "), if (late) "Due" else "", "Next " + listOfNotNull(on?.let(::day), at?.let { "at ${meter(it, unit)}" }).joinToString(" or "), if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.error, if (f.edit) Modifier.clickable { nav.open { PlanPage(p.id, a) } } else Modifier)
                }
                if (f.plans.isEmpty()) Note("“Oil change every ${if (unit == KILOMETER) "8,000 kilometers" else "5,000 miles"} or 6 months”: BookWatch reminds you when it's time.")
            }
            Section("What happened") {
                f.events.forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider()
                    ListRow(
                        Books.eventLabel(e.kind) + e.description.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(), listOfNotNull(f.with[e.partyId], meter(e.meter, unit), e.qty.takeIf { it > 0 }?.let { "${formatQty(it)} ${e.fuelUnit}" }, f.economy[e.id]?.let { "${it / 10}.${it % 10} $per" }, e.expiresOn?.let { "until ${day(it)}" }).filter { it.isNotBlank() }.joinToString(" · "),
                        if (e.costCents != 0L) co.cash(c, e.costCents) else "", day(e.date), if (e.kind == EventKind.FUEL) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary, modifier = if (f.edit) Modifier.clickable { nav.open { EventPage(e.id, id, c, e.kind) } } else Modifier,
                    )
                }
                if (f.events.isEmpty()) Note("Nothing yet.")
            }
            FilesSection("asset", id, c, edit = f.edit)
        }
    }
}

@Composable
private fun PlanPage(id: String?, a: Asset) = RowPage(Tables.servicePlan, id, a.companyId, "Regular service", { it.assetId = a.id; it.lastOn = todayIso() }, { it.name.isNotBlank() && (it.everyMeter > 0 || it.everyMonths > 0) }) { f, p, _ ->
    f.Text("What (oil change, filters …)", p::name)
    Side { if (a.meterUnit.isNotEmpty()) f.Number("Every … ${a.meterUnit}", 1, p::everyMeter, Modifier.weight(1f)); f.Number("Every … months", 0, p::everyMonths, Modifier.weight(1f)) }
    Side { f.Day("Last done on", p::lastOn, Modifier.weight(1f)); if (a.meterUnit.isNotEmpty()) f.Optional("Last done at, ${a.meterUnit}", 1, p::lastMeter, Modifier.weight(1f)) }
}

@Composable
private fun EventPage(id: String?, asset: String, company: String, kind: String) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val form = rememberForm(); val k = rememberChoices(company)
    class M(val e: AssetEvent, var account: String?, val money: Boolean, val plans: List<PickerOption>, val a: Asset, val at: Long?)
    val m = once(id ?: "new") { c ->
        val e = id?.let { c.store.get(Tables.assetEvent, it) } ?: Tables.assetEvent.new(company) { assetId = asset; this.kind = kind; date = todayIso(); fuelUnit = Units.of(c.store.get(Tables.company, company)).fuel }
        M(e, c.store.get(Tables.txn, e.txnId)?.accountId ?: c.store.get(Tables.company, company)?.moneyAccountId, c.can(company, Area.Money), c.store.list(Tables.servicePlan, "asset_id = ?", listOf(asset)).map { PickerOption(it.id, it.name) }, c.store.get(Tables.asset, asset)!!, c.books.vehicles.meter(c.store.get(Tables.asset, asset)!!, c.books.events(asset)))
    }
    if (k == null || m == null) return Loading()
    val e = m.e; val fuel = kind == EventKind.FUEL; val unit = m.a.meterUnit
    form.changes
    FormPage(
        "${Books.eventLabel(kind)} · ${m.a.name}", form, ready = !fuel || e.qty > 0,
        onSave = { core.act({ if (fuel) core.settings.update { it.copy(vehicle = asset) }; nav.back() }) { core.books.saveEvent(e, m.account, m.money) } }, onDelete = if (id == null) null else ({ core.act({ nav.back() }) { core.books.deleteEvent(e) } }), deleteText = "The expense that belongs to it is removed too.",
    ) {
        if (fuel && k.assets.count { it.meterUnit.isNotEmpty() } > 1 && id == null) TextButton({ nav.replace { AssetsPage() } }) { Text("Another vehicle") }
        Side { form.On("Date", e::date, Modifier.weight(1f)); if (unit.isNotEmpty()) form.Optional("Meter, $unit", 1, e::meter, Modifier.weight(1f)) }
        if (unit.isNotEmpty() && m.at != null) Note("Last known: ${meter(m.at, unit)}")
        if (fuel) { Side { form.Number(Units.many(e.fuelUnit).replaceFirstChar(Char::uppercase), 3, e::qty, Modifier.weight(1f)); form.Money("Cost", e::costCents, Modifier.weight(1f)) }; if (e.qty > 0 && e.costCents > 0) Note("${formatPrice(roundDiv(e.costCents * 100_000, e.qty), co.sign(company))} a ${Units.one(e.fuelUnit)}"); form.Check("Filled up", e::fullTank) } else form.Money("Cost", e::costCents)
        form.Pick(if (fuel) "Station" else "With whom", k.suppliers, e::partyId, was = k.was(Tables.party, e.partyId), onAdd = if (mayAdd(company, Area.Contacts)) ({ e.partyId = k.addParty(it) }) else null)
        if (m.money) form.Pick("Paid from", k.accounts, m::account, was = k.was(Tables.moneyAccount, m.account))
        if (kind in listOf(EventKind.INSURANCE, EventKind.REGISTRATION, EventKind.INSPECTION, EventKind.TAX, EventKind.WARRANTY)) form.Day(if (kind == EventKind.TAX) "Next due" else "Runs out", e::expiresOn)
        if (kind == EventKind.SERVICE && m.plans.isNotEmpty()) form.Pick("Which regular service", m.plans, e::planId)
        form.Text(if (kind == EventKind.WARRANTY) "What it covers, claims" else "Description", e::description, lines = 2)
        if (id != null) FilesSection("asset_event", id, company)
    }
}

// ---- Projects

@Composable
fun ProjectsPage() = ListScreen("Projects") {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val rights = rememberRights()
    val rows by load("project", "party") { c -> c.store.of(Tables.project, c.companies()).map { it to c.store.get(Tables.party, it.partyId)?.name } }
    ListPage(
        rows, "projects", "projects", { it.first.id }, { listOf(it.first.name, it.second, it.first.notes) }, listOf(SortBy("Name", false, { it.first.name }) { it.first.name.lowercase() }, SortBy("Due", false, { day(it.first.dueOn) }) { it.first.dueOn ?: "9" }, SortBy("Customer", false, { it.second }) { it.second?.lowercase() ?: "~" }, SortBy("Budget", true, { co.cash(it.first.companyId, it.first.budgetCents) }) { it.first.budgetCents }), company = { it.first.companyId },
        onDelete = if (rights.edit(Area.Projects)) ({ l -> core.deleteAll(l.map { it.first }) }) else null,
        filters = listOf(FilterBy("Customer") { r -> r.first.partyId?.let { PickerOption(it, r.second ?: "?") } }, FilterBy("Status", false) { if (it.first.status == "closed") PickerOption("c", "Finished") else PickerOption("a", "Active") }),
        onAdd = if (rights.edit(Area.Projects)) ({ nav.forCompany(Area.Projects) { c -> nav.open { ProjectEdit(null, c) } } }) else null, onOpen = { nav.open { ProjectPage(it.first.id) } }, empty = "A project groups work orders and purchases to see what something cost.",
    ) { (p, party) -> ListRow(p.name + if (p.archived) " (archived)" else "", co.with(p.companyId, party), if (p.budgetCents > 0) co.cash(p.companyId, p.budgetCents) else "", p.dueOn?.let { "Due ${day(it)}" }.orEmpty(), statusColor(p.status)) }
}

@Composable
private fun ProjectEdit(id: String?, company: String) = RowPage(Tables.project, id, company, "Project", ready = { it.name.isNotBlank() }) { f, p, k ->
    f.Text("Name", p::name); f.Pick("Customer", k.customers, p::partyId, was = k.was(Tables.party, p.partyId))
    Side { f.Choice("Status", listOf("active" to "Active", "closed" to "Finished"), p::status, Modifier.weight(1f)); f.Money("Budget", p::budgetCents, Modifier.weight(1f)) }
    Side { f.Day("Start", p::startOn, Modifier.weight(1f)); f.Day("Due", p::dueOn, Modifier.weight(1f)) }
    f.Text("Notes", p::notes, lines = 2); f.Check("Archived", p::archived)
}

@Composable
fun ProjectPage(id: String) {
    val nav = LocalNav.current; val co = LocalCompanies.current
    class All(val p: Project, val party: String?, val cost: ProjectCost, val docs: List<Document>, val txns: List<Txn>, val money: Boolean, val edit: Boolean)
    val all by load("project", "document", "line", "txn", "txn_split", "time_entry", "time_pause", "party", "member", key = id) { c ->
        val p = c.store.get(Tables.project, id)!!
        All(p, c.store.get(Tables.party, p.partyId)?.name, c.reports.project(p, c.billing, c.periods), c.store.of(Tables.document, listOf(p.companyId), "project_id = ?", listOf(id), "date DESC"), c.store.of(Tables.txn, listOf(p.companyId), "project_id = ?", listOf(id), "date DESC"), c.can(p.companyId, Area.Money, false), c.can(p.companyId, Area.Projects))
    }
    val f = all ?: return Loading(); val c = f.p.companyId
    PlainPage(f.p.name, actions = { if (f.edit) TextButton({ nav.open { ProjectEdit(id, c) } }) { Text("Edit") } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Note(co.with(c, f.party, f.p.notes))
            val over = f.p.budgetCents > 0 && f.cost.cost > f.p.budgetCents
            Tiles(
                Tile(f.cost.hoursMillis.milliseconds.formatHm(), "Worked"), if (f.money) Tile(co.cash(c, f.cost.labor), "Labor") else null, if (f.money) Tile(co.cash(c, f.cost.purchases), "Purchases") else null,
                if (f.money) Tile(co.cash(c, f.cost.cost), if (f.p.budgetCents > 0) "Cost of ${co.cash(c, f.p.budgetCents)} budget" else "Cost in total", over) else null, if (f.money) Tile(co.cash(c, f.cost.invoiced), "Invoiced") else null, if (f.money) Tile(co.cash(c, f.cost.profit), "Profit", f.cost.profit < 0) else null, modifier = Modifier.padding(vertical = 6.dp),
            )
            if (f.money && f.cost.labor == 0L && f.cost.hoursMillis > 0) Note("Labor counts once you enter what people are paid (Settings, company, People).")
            Section("Quotes, work orders, invoices, purchases") {
                f.docs.forEach { d -> ListRow(d.title.ifBlank { title(d)!! }, "${DocKind.of(d.type).label} ${d.number}", if (d.totalCents != 0L) co.cash(c, d.totalCents) else "", DocKind.of(d.type).statusLabel(d.status), statusColor(d.status), modifier = Modifier.clickable { nav.open { DocPage(d.id) } }) }
                if (f.docs.isEmpty()) Note("None yet.")
            }
            if (f.money) Section("Income and expenses") { f.txns.forEach { t -> ListRow(t.memo.ifBlank { "Expense" }, day(t.date), co.cash(c, signed(t)), modifier = Modifier.clickable { nav.open { TxnPage(t, c, t.type) } }) }; if (f.txns.isEmpty()) Note("None yet.") }
            FilesSection("project", id, c, id, f.edit)
        }
    }
}
