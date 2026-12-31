package com.bookwatch.app.ui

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
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalContext
import com.bookwatch.app.BuildConfig
import com.bookwatch.app.ClockFormat
import com.bookwatch.app.ColorSource
import com.bookwatch.app.DarkMode
import com.bookwatch.shared.access.Access
import com.bookwatch.shared.access.Level
import com.bookwatch.shared.access.Role
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.links
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.*
import kotlinx.datetime.DayOfWeek
import kotlinx.serialization.json.JsonElement
import java.io.File

@Composable
fun MoreTab(rights: Rights) {
    val nav = LocalNav.current
    @Composable fun go(title: String, detail: String, show: Boolean = true, page: @Composable () -> Unit) { if (show) { ListRow(title, detail, modifier = Modifier.clickable { nav.open(page) }); HorizontalDivider() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {

        go("People", "Customers and suppliers, with their vehicles, projects and work orders", rights.view(Area.Contacts)) { PeoplePage() }
        go("Projects", "What something cost", rights.view(Area.Projects)) { ProjectsPage() }
        go("Purchasing", "Purchase orders, goods receipts, purchase invoices", rights.view(Area.Purchasing)) { PurchasingPage() }
        go("Receipts", "Receipts, invoices and checks to approve", rights.own(Area.Purchasing)) { ReceiptsPage() }
        go("Inventory", "Items, prices and stock", rights.view(Area.Inventory)) { InventoryPage() }
        go("Vehicles and assets", "Yours and customers': fuel, service, work done, property", rights.view(Area.Assets)) { AssetsPage() }
        go("Settings", "Companies, servers, people, rates, how the app looks") { SettingsPage() }
    }
}

@Composable
private fun PurchasingPage() = ListScreen("Purchasing") {
    val rights = rememberRights(); val types = DocType.PURCHASING
    TabbedPages(types.map { DocKind.of(it).plural }) { i -> DocList(types[i], rights) }
}

/** The very first screen: nothing exists yet. */
@Composable
fun Welcome() {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp)) {
        Text("BookWatch", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text("Time, jobs, invoices, money, vehicles and receipts in one place. Everything works without a connection.")
        BigButton("Start on this phone", MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth()) { nav.open { NewCompany(null) } }
        Note("Sets up your books right here. You can put them on a server later.")
        BigButton("Connect to a server", MaterialTheme.colorScheme.secondary, Modifier.fillMaxWidth()) { nav.open { ConnectPage() } }
        Note("Sign in to your own server, or join someone's company with an invite.")
    }
}

@Composable
private fun NewCompany(server: Connection?) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm()
    val m = remember { object { var name = ""; var me = ""; var personal = false } }
    form.changes
    FormPage("New company", form, saveLabel = "Create", ready = m.name.isNotBlank() && m.me.isNotBlank(), onSave = {
        core.act({ nav.back() }) { val c = core.store.createLocalCompany(m.name.trim(), m.me.trim(), m.personal); if (server != null) core.accounts.move(c.id, server) }
    }) {
        form.Text("Company name (or “Personal”)", m::name, caps = KeyboardCapitalization.Words); form.Text("Your name", m::me, caps = KeyboardCapitalization.Words); form.Check("Personal finances, not a business", m::personal)
        Note("This only picks the categories it starts with. You can change everything later, and keep several sets of books side by side.")
        if (server != null) Note("It will live on ${server.url}.")
    }
}

@Composable
fun ConnectPage() {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm()
    val m = remember { object { var url = ""; var how = "login"; var code = ""; var name = ""; var user = ""; var pass = "" } }
    form.changes; val fresh = m.how != "login"
    var busy by remember { mutableStateOf(false) }
    FormPage("Connect to a server", form, saveLabel = "Connect", ready = !busy && m.url.isNotBlank() && m.user.isNotBlank() && (if (fresh) m.pass.length >= 10 && m.code.isNotBlank() && m.name.isNotBlank() else m.pass.isNotEmpty()), onSave = {
        busy = true
        core.scope.let {
            core.act({ problem: Exception? -> busy = false; if (problem == null) { nav.back(); core.say("Connected.") } else core.say(Core.friendly(problem)) }) {
                try {
                    when (m.how) { "login" -> core.accounts.login(m.url, m.user, m.pass); "join" -> core.accounts.join(m.url, m.code, m.name, m.user, m.pass); else -> core.accounts.setup(m.url, m.code, m.name, m.user, m.pass) }
                    null
                } catch (e: Exception) { e }
            }
        }
    }) {
        form.Text("Server address", m::url, type = KeyboardType.Uri, hint = "Like https://books.example.com, or http://192.168.1.20:8080 at home")
        form.Choice("I", listOf("login" to "have a login there", "join" to "have an invite code", "setup" to "am setting up a new server"), m::how)
        if (fresh) { form.Text(if (m.how == "join") "Invite code" else "Setup code (in the server's log)", m::code, caps = KeyboardCapitalization.Characters); form.Text("Your name", m::name, caps = KeyboardCapitalization.Words) }
        form.Text("User name", m::user, caps = KeyboardCapitalization.None); form.Text(if (fresh) "Password, at least 10 characters" else "Password", m::pass, type = KeyboardType.Password)
    }
}

// ---- Settings

@Composable
fun SettingsPage() = PlainPage("Settings") { pad ->
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current; val context = LocalContext.current; val s by core.settings.settings.collectAsState()
    class Place(val link: Link, val server: Connection?, val waiting: Long)
    val places by load("_link", "company", *Tables.all.map { it.name }.toTypedArray()) { c -> val by = c.store.connections().associateBy { it.id }; c.store.links().map { Place(it, by[it.connectionId], if (it.connectionId == null) 0 else c.store.unsent(it)) } }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); nav.forCompany(Area.Purchasing, own = true) { c -> core.settings.update { it.copy(receiptFolder = uri.toString(), receiptCompany = c) }; core.say("Open Receipts to read what is in it.") } }
    }
    val timewatch = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) nav.forCompany(Area.Admin) { c -> importTimewatch(core, context, uri, c) } }
    val admins = rememberRights()
    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Section("Companies") {
            places.orEmpty().forEach { p ->
                val l = p.link
                val state = when { p.server == null -> "Only on this phone"; l.problem.isNotEmpty() -> l.problem; l.lastSync == 0L -> "Not synced yet"; else -> "Synced ${day(local(l.lastSync).date.toString())}, ${clock(l.lastSync)}" }
                ListRow(co.name(l.companyId), listOfNotNull(p.server?.url?.substringAfter("://"), state, p.waiting.takeIf { it > 0 }?.let { "$it waiting to be sent" }).joinToString(" · "), edge = if (l.problem.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { nav.open { CompanyPage(l.companyId) } })
                HorizontalDivider()
            }
            FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) { BigButton("New company", MaterialTheme.colorScheme.primary) { nav.open { NewCompany(null) } }; BigButton("Connect to a server") { nav.open { ConnectPage() } } }
        }
        val servers = places.orEmpty().mapNotNull { it.server }.plus(core.store.connections()).distinctBy { it.id }
        if (servers.isNotEmpty()) Section("Logins") { servers.forEach { c -> ListRow(c.url.substringAfter("://"), "Signed in as ${c.username}", modifier = Modifier.clickable { nav.open { LoginPage(c) } }) } }
        Section("How it looks") {
            Setting("Colors", ColorSource.entries.map { it to it.label }, s.colors) { v -> core.settings.update { it.copy(colors = v) } }
            Setting("Dark mode", DarkMode.entries.map { it to it.label }, s.darkMode) { v -> core.settings.update { it.copy(darkMode = v) } }
            Switch2("True black in dark mode", s.pureBlack) { v -> core.settings.update { it.copy(pureBlack = v) } }
            Switch2("Christmas theme in December", s.holidayThemes) { v -> core.settings.update { it.copy(holidayThemes = v) } }
            Setting("Clock", ClockFormat.entries.map { it to it.label }, s.clock) { v -> core.settings.update { it.copy(clock = v) } }
            Setting("Week starts on", listOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY, DayOfWeek.SATURDAY).map { it to it.name.lowercase().replaceFirstChar(Char::uppercase) }, s.firstDayOfWeek) { v -> core.settings.update { it.copy(firstDayOfWeek = v) } }
        }
        Section("Notifications") {
            Switch2("Show the running timer", s.timerNotification) { v -> core.settings.update { it.copy(timerNotification = v) } }
            Switch2("Remind me of what is due", s.reminders) { v -> core.settings.update { it.copy(reminders = v) } }
        }
        Section("New versions") {
            Switch2("Check for new versions", s.checkUpdates) { v -> core.settings.update { it.copy(checkUpdates = v) } }
            Note("Asks GitHub when the app opens, at most once a day. Nothing about you or your books is sent. This is for this phone only; a server has its own switch in the settings of its web page.")
        }
        if (admins.own(Area.Purchasing)) Section("Receipts folder") {
            Note(s.receiptFolder?.let { "Pictures and PDFs in “${Uri.decode(it).substringAfterLast(':')}” are read for ${co.name(s.receiptCompany.orEmpty())} when you open Receipts. The files stay where they are." } ?: "Pick a folder on this phone, like the one your scanner app saves to. New pictures and PDFs in it are then read when you open Receipts.")
            Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) { BigButton("Pick a folder") { folder.launch(null) }; if (s.receiptFolder != null) TextButton({ core.settings.update { it.copy(receiptFolder = null) } }) { Text("Stop") } }
        }
        if (admins.edit(Area.Admin)) Section("Bring in Timewatch") { Note("In Timewatch, export the database, then pick that file here. Clients become customers, projects become work orders, and tasks become the groups on them, and time, rates, invoices and payments come along. Doing it again only adds what is new."); BigButton("Pick the export", modifier = Modifier.padding(top = 8.dp)) { timewatch.launch(arrayOf("*/*")) } }
        Section("About") { ListRow("BookWatch ${BuildConfig.VERSION_NAME}", "Updates, and what changed in each version", modifier = Modifier.clickable { nav.open { AboutPage() } }) }
    }
}

@Composable
private fun <V> Setting(label: String, options: List<Pair<V, String>>, value: V, onPick: (V) -> Unit) =
    PickerField(label = label, options = options.map { PickerOption(it.first.toString(), it.second) }, selectedLabel = options.firstOrNull { it.first == value }?.second, selectedId = value.toString(), onSelect = { id -> options.firstOrNull { it.first.toString() == id }?.let { onPick(it.first) } }, modifier = gap, noneLabel = null)

@Composable
private fun Switch2(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, onChange) }

@Composable
private fun LoginPage(c: Connection) = PlainPage(c.url.substringAfter("://")) { pad ->
    val core = LocalCore.current; val nav = LocalNav.current; val rows by load("_link") { it.store.links().filter { l -> l.connectionId == c.id } }
    val me = remember { mutableStateOf<Session?>(null) }
    LaunchedEffect(c.id) { me.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { core.sync.api(c).get("/me", Session.serializer()) }.getOrNull() } }
    val accept = remember { object { var code = "" } }; var asking by remember { mutableStateOf(false) }; var leaving by remember { mutableStateOf(false) }
    val local by load("_link") { x -> x.store.links().filter { it.connectionId == null }.map { it.companyId } }; val co = LocalCompanies.current
    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Section("Signed in as ${c.username}") {
            Text(c.url)
            FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                BigButton("Use an invite") { asking = true }
                if (me.value?.admin == true) BigButton("New company there", MaterialTheme.colorScheme.primary) { nav.open { NewCompany(c) } }
                BigButton("Sign-ins") { nav.open { SignInsPage(c) } }
                BigButton("Change password") { nav.open { PasswordPage(c) } }
                BigButton("Sign out", MaterialTheme.colorScheme.error) { leaving = true }
            }
        }
        if (me.value?.admin == true && local.orEmpty().isNotEmpty()) Section("Move here from this phone") { local.orEmpty().forEach { id -> Row(verticalAlignment = Alignment.CenterVertically) { Text(co.name(id), Modifier.weight(1f)); TextButton({ core.act({ core.say("${co.name(id)} is now on the server.") }) { core.accounts.move(id, c) } }) { Text("Move") } } } }
        if (me.value?.admin == true) Section("Other people's servers") { Note("Do you also work for someone with their own BookWatch server? Link it once on your server's web page (Settings, Link another server). Their company then shows up on every phone where you sign in to your own server.") }
    }
    if (asking) AlertDialog({ asking = false }, { TextButton({ asking = false; core.act({ core.say("Joined.") }) { core.accounts.accept(c, accept.code) } }) { Text("Join") } }, dismissButton = { TextButton({ asking = false }) { Text("Cancel") } }, title = { Text("Invite code") }, text = { rememberForm().Text("Code", accept::code, caps = KeyboardCapitalization.Characters) })
    if (leaving) ConfirmDeleteDialog("Sign out?", "${rows.orEmpty().joinToString { co.name(it.companyId) }.ifEmpty { "Nothing" }} will be removed from this phone. Everything stays on the server.", { leaving = false; core.act({ nav.back() }) { core.accounts.signOut(c) } }, { leaving = false }, "Sign out")
}

@Composable
private fun PasswordPage(c: Connection) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm(); val m = remember { object { var now = ""; var new = "" } }
    form.changes
    FormPage("Change password", form, ready = m.now.isNotEmpty() && m.new.length >= 10, onSave = { core.act({ _: JsonElement -> nav.back(); core.say("Changed. Other devices have to sign in again.") }) { core.sync.api(c).post("/password", PasswordChange.serializer(), PasswordChange(m.now, m.new), JsonElement.serializer()) } }) { form.Text("Password now", m::now, type = KeyboardType.Password); form.Text("New one, at least 10 characters", m::new, type = KeyboardType.Password) }
}

@Composable
private fun CompanyPage(id: String) {
    val core = LocalCore.current; val nav = LocalNav.current; val co = LocalCompanies.current
    class All(val c: Company, val link: Link, val rules: Access, val server: Connection?, val people: List<Member>, val rates: List<Rate>, val taxes: List<TaxRate>, val conflicts: List<Conflict>, val refused: List<Pair<Entity, String>>, val projects: List<PickerOption>)
    val all by load("company", "_link", "member", "rate", "tax_rate", "conflict", *Tables.all.map { it.name }.toTypedArray(), key = id) { c ->
        val l = c.store.link(id); val row = c.store.get(Tables.company, id)
        if (l == null || row == null) null else All(row, l, l.accessRules(), c.store.connections().firstOrNull { it.id == l.connectionId }, c.store.of(Tables.member, listOf(id)), c.store.of(Tables.rate, listOf(id), order = "name"), c.store.of(Tables.taxRate, listOf(id), order = "name"), c.store.of(Tables.conflict, listOf(id), "resolved = 0"), c.store.refused(id), Choices(c.store, id, c.documents).projects)
    }
    var leaving by remember { mutableStateOf(false) }
    val a = all
    PlainPage(co.name(id), actions = { if (a?.rules?.edit(Area.Admin) == true) TextButton({ nav.open { CompanyEdit(id) } }) { Text("Edit") } }) { pad ->
        if (a == null) return@PlainPage Loading()
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (a.refused.isNotEmpty()) Section("Not accepted by the server") {
                Note("These changes are only on this phone. Fix them and send them again, or give them up.")
                a.refused.forEach { (e, why) -> Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(((e.values["name"] ?: e.values["number"] ?: e.values["memo"]) as? String)?.ifBlank { null } ?: History.kind(e.table.name)); Note(why, error = true) }; TextButton({ core.act { core.store.dropRefused(e); core.syncer.now() } }) { Text("Give up") } } }
                BigButton("Send again") { core.act { core.store.retryRefused(id); core.syncer.now(tell = true) } }
            }
            if (a.conflicts.isNotEmpty() && a.rules.edit(Area.Admin)) Section("Changed on two devices at once") {
                Note("The later change was kept. This is what the other one said.")
                a.conflicts.forEach { x -> Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("${History.kind(x.tableName)}: ${History.label(x.columnName)}"); Note("Kept “${x.kept.orEmpty()}”, other “${x.lost.orEmpty()}”") }; TextButton({ core.act { x.resolved = true; core.store.save(x) } }) { Text("OK") } } }
            }
            if (co.several && a.rules.own(Area.Time)) Section("My hours here") {
                Setting("Also keep them in", listOf<Pair<String?, String>>(null to "Nowhere else") + co.list.filter { it.id != id }.map { it.id to it.name }, a.link.mirrorTo) { to -> core.act { core.store.saveLink(core.store.link(id)!!.copy(mirrorTo = to)); core.store.poke() } }
                Note("Time you record for ${co.name(id)} is then copied into your own company as well, so your own books have all your hours. It counts from the next entry on.")
            }
            if (a.rules.view(Area.Admin)) Section("People", action = { if (a.rules.edit(Area.Admin) && a.server != null) TextButton({ nav.open { InvitePage(id, a.server) } }) { Text("Invite") } }) {
                a.people.forEach { p -> ListRow(p.name, if (p.active) roleName(p.access) else "No access", if (p.payCents > 0) "${co.cash(id, p.payCents)}/h" else "", modifier = if (a.rules.edit(Area.Admin)) Modifier.clickable { nav.open { PersonPage(p.id, id) } } else Modifier) }
                if (a.server == null) Note("To let someone else in, move this company to a server first.")
            }
            if (a.rules.view(Area.Sales)) {
                val e = a.rules.edit(Area.Sales)
                Section("Hourly rates", action = { if (e) TextButton({ nav.open { RatePage(null, id) } }) { Text("Add") } }) { a.rates.forEach { r -> ListRow(r.name, r.overtimeDailyMinutes?.let { "Overtime after ${it / 60.0} h a day" }.orEmpty(), "${co.cash(id, r.hourlyCents)}/h", modifier = if (e) Modifier.clickable { nav.open { RatePage(r.id, id) } } else Modifier) }; if (a.rates.isEmpty()) Note("None yet.") }
                Section("Sales taxes", action = { if (e) TextButton({ nav.open { TaxPage(null, id) } }) { Text("Add") } }) { a.taxes.forEach { r -> ListRow(r.name, listOfNotNull("materials".takeIf { r.taxMaterials }, "labor".takeIf { r.taxLabor }, "purchases charged on".takeIf { r.taxPurchases }, "mileage".takeIf { r.taxMileage }).joinToString(", ").ifEmpty { "nothing" }.let { "On $it" }, formatPercent(r.percent), modifier = if (e) Modifier.clickable { nav.open { TaxPage(r.id, id) } } else Modifier) }; if (a.taxes.isEmpty()) Note("None yet.") }
            }
            if (a.rules.edit(Area.Admin)) { UnitsSection(a.c); AccountingSection(a.c); YearsSection(a.c) }
            if (a.rules.view(Area.Admin)) Section("History", action = { if (a.server != null) TextButton({ nav.open { HistoryPage(id) } }) { Text("Show") } }) {
                Note(if (a.server != null) "Everything anyone has changed in this company: who, when, and what it was before." else "The server keeps track of who changed what. This company is only on this phone, so it has no history.")
            }
            if (a.server != null) KeepSection(id, a.projects)
            Section(if (a.server == null) "Only on this phone" else "On ${a.server.url.substringAfter("://")}") {
                if (a.server == null) { Note("If the phone is lost, so are these books. Move them to a server under Settings, Logins."); BigButton("Delete this company", MaterialTheme.colorScheme.error, Modifier.padding(top = 8.dp)) { leaving = true } }
                else { Note("What you may do here: ${roleName(a.link.access)}."); BigButton("Remove from this phone", MaterialTheme.colorScheme.error, Modifier.padding(top = 8.dp)) { leaving = true } }
            }
            if (leaving) once(id) { it.store.unsent(a.link) }?.let { n ->
                ConfirmDeleteDialog(
                    if (a.server == null) "Delete ${co.name(id)}?" else "Remove ${co.name(id)}?",
                    if (a.server == null) "All its books on this phone are erased. There is no other copy, and this can't be undone." else if (n > 0) "$n changes haven't been sent to the server yet and would be lost. Everything else stays on the server." else "Everything stays on the server. Sign in again to get it back.",
                    { leaving = false; nav.back(); core.act { core.accounts.leave(id) } }, { leaving = false }, if (a.server == null) "Erase" else "Remove",
                )
            }
        }
    }
}

/** What this phone keeps. The server always has everything. */
@Composable
private fun KeepSection(id: String, projects: List<PickerOption>) {
    val core = LocalCore.current; val r by load("_link", key = id) { it.store.keepRules(id) }; val k = r ?: return
    fun save(n: KeepRules) = core.act({ core.syncer.now() }) { core.store.saveKeepRules(id, n) }
    Section("Kept on this phone") {
        Setting("Records of", listOf<Pair<Int?, String>>(0 to "This year", 1 to "This and last year", 2 to "The last 2 years and this one", 5 to "The last 5 years and this one", null to "All years"), k.years) { save(k.copy(years = it)) }
        Setting("Pictures, videos and PDFs", listOf(KeepRules.Media.Viewed to "Only what I've opened", KeepRules.Media.Recent to "Recent ones", KeepRules.Media.All to "All of them"), k.media) { save(k.copy(media = it)) }
        if (k.media == KeepRules.Media.Recent) Setting("Recent means", listOf(1 to "The last month", 3 to "The last 3 months", 6 to "The last 6 months", 12 to "The last year"), k.mediaMonths) { save(k.copy(mediaMonths = it)) }
        Switch2("Download files on Wi-Fi only", k.filesOnWifiOnly) { save(k.copy(filesOnWifiOnly = it)) }
        if (projects.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { Note("Always keep, with all pictures:", Modifier.weight(1f)); MultiFilterChip("Projects" + if (k.projects.isEmpty()) "" else " (${k.projects.size})", projects, k.projects) { save(k.copy(projects = it)) } }
        Note("Open work orders, unpaid invoices and everything that belongs to them always stay. The server keeps everything forever, and changes that aren't sent yet are never removed.")
    }
}

@Composable
private fun CompanyEdit(id: String) {
    val logos by load("attachment", key = id) { c -> c.store.list(Tables.attachment, "owner_id = ?", listOf(id)).filter { it.mime.startsWith("image/") }.map { PickerOption(it.id, it.name) } }
    RowPage(Tables.company, id, id, "Company", ready = { it.name.isNotBlank() }, deletable = false) { f, c, k ->
        f.Text("Name", c::name, caps = KeyboardCapitalization.Words); f.Text("Address", c::address, lines = 2)
        Side { f.Text("Phone", c::phone, Modifier.weight(1f), type = KeyboardType.Phone); f.Text("Email", c::email, Modifier.weight(1f), type = KeyboardType.Email) }
        Side { f.Pick("Usual hourly rate", k.rates, c::rateId, Modifier.weight(1f)); f.Pick("Usual sales tax", k.taxes, c::taxRateId, Modifier.weight(1f)) }
        f.Pick("Usual account", k.accounts, c::moneyAccountId)
        Side { f.Number("Days to pay", 0, c::dueDays, Modifier.weight(1f)); f.Number("Per ${Units.one(Units.of(c).distance)}", 4, c::mileagePrice, Modifier.weight(1f)); f.Text("Currency", c::currency, Modifier.weight(0.7f)) }
        f.Number("Usual markup on purchases, %", 3, c::defaultMarkupPercent); f.Text("Printed at the bottom of quotes", c::quoteTerms, lines = 2); f.Text("Printed at the bottom of invoices", c::invoiceTerms, lines = 2)
        FilesSection("company", id, id)
        if (logos.orEmpty().isNotEmpty()) f.Pick("Logo on quotes and invoices", logos.orEmpty(), c::logoId, none = "No logo") else Note("Add a picture above to use it as the logo.")
    }
}

@Composable
private fun RatePage(id: String?, company: String) = RowPage(Tables.rate, id, company, "Rate", ready = { it.name.isNotBlank() && it.overtimePercent >= 100 }) { f, r, _ ->
    f.Text("Name", r::name); f.Money("Per hour", r::hourlyCents)
    val hours = remember(r) { object { fun get(v: Long?) = v?.let { it * 1000 / 60 }; fun set(v: Long?) = v?.let { it * 60 / 1000 } } }
    Side { f.Number("Overtime after … hours a day", 3, { hours.get(r.overtimeDailyMinutes) }, { r.overtimeDailyMinutes = hours.set(it) }, Modifier.weight(1f)); f.Number("… hours a week", 3, { hours.get(r.overtimeWeeklyMinutes) }, { r.overtimeWeeklyMinutes = hours.set(it) }, Modifier.weight(1f)) }
    f.Number("Overtime pays … % of the rate", 0, r::overtimePercent); Note("Time already recorded keeps the rate it had.")
}

@Composable
private fun TaxPage(id: String?, company: String) = RowPage(Tables.taxRate, id, company, "Sales tax", ready = { it.name.isNotBlank() }) { f, r, _ ->
    f.Text("Name, for example the state", r::name); f.Number("Percent", 3, r::percent)
    Note("What it applies to. That differs from state to state.", Modifier.padding(top = 8.dp))
    f.Check("Materials", r::taxMaterials); f.Check("Labor", r::taxLabor); f.Check("Purchases charged on", r::taxPurchases); f.Check("Mileage", r::taxMileage)
    Note("Every line of a quote or invoice can still be changed by hand. Existing documents stay as they are.")
}

/** Imperial or metric. It belongs to the company, because prices per mile and invoices have to agree for everyone in it. */
@Composable
private fun UnitsSection(c: Company) {
    val core = LocalCore.current; var asking by remember { mutableStateOf<Units?>(null) }; val now = Units.of(c)
    Section("Units") {
        Setting("Distance and fuel", Units.entries.map { it to it.label }, now) { if (it != now) asking = it }
        Note(now.hint)
    }
    asking?.let { to ->
        ConfirmDeleteDialog("Switch to ${to.label.lowercase()} units?", to.warning(c), { asking = null; core.act({ core.say("${to.label} units are on.") }) { core.books.setUnits(c.id, to) } }, { asking = null }, "Switch")
    }
}

@Composable
private fun Explained(title: String, text: String) { Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold); Note(text) }

/** Cash or accrual, with a warning before it changes. */
@Composable
private fun AccountingSection(c: Company) {
    val core = LocalCore.current; var asking by remember { mutableStateOf<Accounting?>(null) }; val now = Accounting.of(c)
    Section("Accounting") {
        Setting("Income and spending count as", Accounting.entries.map { it to it.label }, now) { if (it != now) asking = it }
        Accounting.entries.forEach { Explained(it.label, it.hint) }
        Explained("Example", Accounting.EXAMPLE); Explained("Which one?", Accounting.CHOOSING)
    }
    asking?.let { to ->
        ConfirmDeleteDialog("Switch to ${to.label.lowercase()} accounting?", Accounting.warning(to), { asking = null; core.act({ core.say("${to.label} accounting is on.") }) { core.store.get(Tables.company, c.id)?.let { it.accounting = to.key; core.store.save(it) } } }, { asking = null }, "Switch")
    }
}

/** Finished years nobody can change until they are unlocked. */
@Composable
private fun YearsSection(c: Company) {
    val core = LocalCore.current; var asking by remember { mutableStateOf<Int?>(null) }
    val closed = ClosedYears.parse(c.closedYears)
    val years by load("company", "document", "txn", "stock_move", "asset_event", "time_entry", key = c.id) { it.store.yearsToClose(c.id, todayIso(), zone) }
    val onServer = once("onServer${c.id}") { it.store.link(c.id)?.connectionId != null } == true
    Section("Closed years") {
        Note("Nobody can change the invoices, money, time and stock of a closed year. Invoices from it can still be paid. If you find a mistake, unlock the year, correct it, and close it again.")
        val none = years?.isEmpty() == true
        if (onServer) Note((if (none) "There is nothing from a finished year here. " else "") + "Years this phone no longer keeps can be closed on the web page.", Modifier.padding(top = 8.dp))
        else if (none) Note("No finished year has anything in it yet. Once one does, you can close it here.", Modifier.padding(top = 8.dp))
        years.orEmpty().forEach { y ->
            ListRow("$y", if (y in closed) "Closed" else "Open", if (y in closed) "Unlock" else "Close", edge = if (y in closed) MaterialTheme.colorScheme.primary else null, endColor = MaterialTheme.colorScheme.secondary, modifier = Modifier.clickable { asking = y })
        }
    }
    asking?.let { y ->
        val shut = y in closed
        ConfirmDeleteDialog(
            if (shut) "Unlock $y?" else "Close $y?", if (shut) "Its records can then be changed again until you close it." else "Its invoices, money, time and stock can't be changed until you unlock it.",
            { asking = null; core.act({ core.say(if (shut) "$y is unlocked." else "$y is closed.") }) { core.store.closeYear(c.id, y, !shut, todayIso()) } }, { asking = null }, if (shut) "Unlock" else "Close",
        )
    }
}

/** Who changed what, newest first. It lives on the server; older changes are fetched when asked for. */
@Composable
private fun HistoryPage(company: String, signIn: SignIn? = null) = ListScreen(signIn?.let { "${it.person}, ${it.device}" } ?: "History") {
    val core = LocalCore.current; val co = LocalCompanies.current
    var list by remember { mutableStateOf<List<Happening>?>(null) }; var next by remember { mutableStateOf(0L) }; var busy by remember { mutableStateOf(true) }
    fun fetch(before: Long) {
        busy = true
        core.act({ r: Pair<List<Happening>, Long> -> list = list.orEmpty() + r.first; next = r.second; busy = false }) {
            try {
                val r = core.sync.history(company, before, signIn?.id.orEmpty()) ?: throw BookException("This company isn't on a server.")
                History.tell(r, co.sign(company), zone) to r.next
            } catch (e: Exception) { busy = false; throw e }
        }
    }
    LaunchedEffect(company) { fetch(0) }
    ListPage(
        list, "history${signIn?.id.orEmpty()}", "changes", { "${it.version}" }, { listOf(it.who, it.device, it.kind, it.title, it.action) + it.lines },
        listOf(SortBy("Date", true, { h -> day(local(h.at).date.toString()) }) { it.version }, SortBy("Who", false, { it.who }) { it.who.lowercase() }),
        date = { local(it.at).date.toString() },
        filters = listOf(FilterBy("Who") { PickerOption(it.who, it.who) }, FilterBy("Sign-in") { PickerOption(it.session, if (it.device.isEmpty()) "Not written down" else "${it.who}, ${it.device}, since ${day(local(it.since).date.toString())}") }, FilterBy("Where", false) { h -> (if (h.web) "Web page" else "App").let { PickerOption(it, it) } }, FilterBy("Kind") { PickerOption(it.kind, it.kind) }, FilterBy("Change", false) { PickerOption(it.action, it.action) }),
        header = { _, _ ->
            item("more") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    val oldest = list?.minOfOrNull { it.at }
                    if (busy) Note("Asking the server…") else if (oldest == null && next == 0L) TextButton({ fetch(0) }) { Text("Try again") }
                    else if (next == 0L) Note("Everything is loaded.")
                    else { Note("Loaded back to ${day(local(oldest ?: 0).date.toString())}. Search and filters only look at what is loaded."); TextButton({ fetch(next) }) { Text("Load older changes") } }
                }
            }
        },
    ) { h ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row { Text(h.title.ifBlank { h.kind }, Modifier.weight(1f), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold); Text(h.action, color = if (h.action == "deleted") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
            Note("${h.kind} · ${h.who}${if (h.device.isNotEmpty()) ", ${h.device}" else if (h.web) " on the web" else ""} · ${day(local(h.at).date.toString())}, ${clock(h.at)}")
            h.lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** Who is signed in on a server and who was: everyone for its owner, otherwise only this person's own. */
@Composable
private fun SignInsPage(c: Connection) = ListScreen("Sign-ins") {
    val core = LocalCore.current; val co = LocalCompanies.current; val nav = LocalNav.current
    var list by remember { mutableStateOf<List<SignIn>?>(null) }; var ending by remember { mutableStateOf<List<SignIn>>(emptyList()) }; var asking by remember { mutableStateOf<SignIn?>(null) }
    val firms by load("_link") { x -> x.store.links().filter { it.connectionId == c.id && it.accessRules().view(Area.Admin) }.map { it.companyId } }
    LaunchedEffect(c.id) { core.act({ r: List<SignIn> -> list = r }) { core.sync.signIns(c) } }
    fun time(ms: Long) = "${day(local(ms).date.toString())}, ${clock(ms)}"
    ListPage(
        list, "signins", "sign-ins", { it.id }, { listOf(it.person, it.username, it.device, it.address, it.how) },
        listOf(SortBy("Last used", true, { day(local(it.used).date.toString()) }) { it.used }, SortBy("Signed in", true, { day(local(it.since).date.toString()) }) { it.since }, SortBy("Person", false, { it.person }) { it.person.lowercase() }),
        date = { local(it.used).date.toString() },
        filters = listOf(FilterBy("Status", false) { s -> (if (s.ended == 0L) "Signed in" else "Ended").let { PickerOption(it, it) } }, FilterBy("Person") { PickerOption(it.userId, it.person) }, FilterBy("Where", false) { s -> (if (s.web) "Web page" else "App").let { PickerOption(it, it) } }, FilterBy("Device") { PickerOption(it.device, it.device) }),
        selectable = true,
        actions = { some, clear -> val able = some.filter { it.ended == 0L && !it.current }; TextButton({ ending = able; clear() }, enabled = able.isNotEmpty()) { Text("End") } },
        onOpen = { s -> firms.orEmpty().let { f -> if (f.size == 1) nav.open { HistoryPage(f[0], s) } else if (f.size > 1) asking = s } },
    ) { s ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row { Text(s.person, Modifier.weight(1f), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold); Text(if (s.current) "This one" else if (s.ended == 0L) "Signed in" else "Ended", color = if (s.ended == 0L) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
            Text(listOf(s.device, s.address).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            Note("Signed in ${time(s.since)} · last used ${time(s.used)}")
            if (s.ended != 0L) Note("${s.how.ifEmpty { "Ended" }} · ${time(s.ended)}")
        }
    }
    if (ending.isNotEmpty()) ConfirmDeleteDialog(
        ending.singleOrNull()?.let { "End the sign-in of ${it.person} on ${it.device}?" } ?: "End these ${ending.size} sign-ins?", "The device has to sign in again before it can send or get anything. What is already on a phone or computer stays there.",
        { val ids = ending.map { it.id }; ending = emptyList(); core.act({ r: List<SignIn> -> list = r; core.say("Ended.") }) { core.sync.endSignIns(c, ids) } }, { ending = emptyList() }, "End",
    )
    asking?.let { s -> AlertDialog({ asking = null }, { TextButton({ asking = null }) { Text("Cancel") } }, title = { Text("Show what was changed in") }, text = { Column { firms.orEmpty().forEach { f -> TextButton({ asking = null; nav.open { HistoryPage(f, s) } }) { Text(co.name(f)) } } } }) }
}

private fun roleName(a: String) = Role.entries.firstOrNull { it.access.split(',').toSet() == a.split(',').toSet() }?.label ?: "Custom"

/** One level for each area. "Own" only means something for time and receipts. */
@Composable
private fun AccessFields(f: Form, get: () -> String, set: (String) -> Unit) = Section("What they may do") {
    f.changes
    Area.entries.forEach { area ->
        val now = Access.decode(get(), null)
        Setting(area.label, buildList { add(Level.None to "Nothing"); if (area == Area.Time || area == Area.Purchasing) add(Level.Own to "Only their own"); add(Level.View to "See everything"); add(Level.Edit to "See and change") }, now.level(area)) { l -> set(Access(Area.entries.associateWith { if (it == area) l else now.level(it) }, null).encode()); f.touched() }
        if (area.hint.isNotEmpty()) Note(area.hint)
    }
}

@Composable
private fun PersonPage(id: String, company: String) = RowPage(Tables.member, id, company, "Person", ready = { it.name.isNotBlank() }, deletable = false, auto = false) { f, p, _ ->
    val mine = once(company) { it.store.link(company)?.memberId }
    f.Text("Name", p::name, caps = KeyboardCapitalization.Words); f.Money("What they are paid an hour", p::payCents); Note("Used for what projects cost. Only people who may see Company and people see it.")
    if (mine != null && mine != id) { f.Check("Has access", p::active); AccessFields(f, { p.access }) { p.access = it } }
}

@Composable
private fun InvitePage(company: String, server: Connection) {
    val core = LocalCore.current; val nav = LocalNav.current; val form = rememberForm(); val context = LocalContext.current
    val m = remember { object { var name = ""; var role = Role.TimeOnly.access; var access = Role.TimeOnly.access; var pay = 0L } }
    var made by remember { mutableStateOf<Invite?>(null) }
    form.changes
    val i = made
    if (i != null) return PlainPage("Invite for ${i.name}") { pad ->
        val text = "Install BookWatch, choose “Connect to a server”, then “have an invite code”.\nServer: ${server.url}\nCode: ${i.code}"
        Column(Modifier.padding(pad).padding(16.dp), Arrangement.spacedBy(8.dp)) {
            SelectionContainer { Column { Text(server.url); Text(i.code, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold) } }
            Note("Works once, until ${day(local(i.expiresAt).date.toString())}. It can be used in the app or on the server's web page.")
            BigButton("Share") { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Invite")) }
            BigButton("Done", MaterialTheme.colorScheme.primary) { nav.back() }
        }
    }
    FormPage("Invite someone", form, saveLabel = "Make invite", ready = m.name.isNotBlank() && m.access.isNotEmpty(), onSave = { core.act({ x: Invite -> made = x }) { core.sync.api(server).post("/companies/$company/invites", InviteRequest.serializer(), InviteRequest(m.name.trim(), m.access, m.pay), Invite.serializer()) } }) {
        form.Text("Name", m::name, caps = KeyboardCapitalization.Words)
        val pick = remember { object { var v: String get() = m.role; set(x) { m.role = x; m.access = x } } }
        form.Choice("As", Role.entries.map { it.access to it.label }, pick::v); form.Money("What they are paid an hour", m::pay)
        AccessFields(form, { m.access }) { m.access = it }
    }
}

/** Reads a Timewatch database that was exported to a file. */
private fun importTimewatch(core: Core, context: android.content.Context, uri: Uri, company: String) {
    core.say("Reading Timewatch…")
    core.act({ r: TimewatchImport.Result -> core.say(if (r.customers + r.orders + r.entries + r.invoices == 0) "Everything in it is here already." else "Added ${r.entries} time entries, ${r.customers} customers, ${r.orders} work orders and ${r.invoices} invoices.") }) {
        val f = File(context.cacheDir, "timewatch.db")
        try {
            context.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
            SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY) { throw BookException("That file isn't a Timewatch export.") }.use { db ->
                val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
                if ("time_entry" !in tables || "client" !in tables) throw BookException("That file isn't a Timewatch export.")
                TimewatchImport(core.store, company, zone) { t ->
                    if (t !in tables) emptyList() else db.rawQuery("SELECT * FROM \"$t\"", null).use { c ->
                        buildList { while (c.moveToNext()) add((0 until c.columnCount).associate { i -> c.getColumnName(i) to when (c.getType(i)) { Cursor.FIELD_TYPE_NULL -> null; Cursor.FIELD_TYPE_INTEGER -> c.getLong(i); Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).toLong(); else -> c.getString(i) } }) }
                    }
                }.run()
            }
        } catch (e: android.database.sqlite.SQLiteException) { throw BookException("That file isn't a Timewatch export.") } finally { f.delete(); File(f.path + "-journal").delete() }
    }
}
