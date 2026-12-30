package com.bookwatch.app.ui.kit

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bookwatch.app.Core
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bookwatch.shared.domain.BookException

val LocalCore = staticCompositionLocalOf<Core> { error("no core") }
val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }

/** The pages open on top of the tabs, newest last. */
@Stable
class Nav(private val core: Core) {
    class Page(val id: Int, val content: @Composable () -> Unit)
    val stack = mutableStateListOf<Page>()
    private var count = 0
    var tab by mutableIntStateOf(0)
    internal var asking by mutableStateOf<Ask?>(null)
    internal class Ask(val companies: List<Pair<String, String>>, val then: (String) -> Unit)

    fun open(content: @Composable () -> Unit) { stack += Page(++count, content) }
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    fun replace(content: @Composable () -> Unit) { back(); open(content) }

    /** Something new belongs to a company: the only one there is, or the one that gets picked. */
    fun forCompany(area: Area, own: Boolean = false, then: (String) -> Unit) = core.act(then = { list: List<Pair<String, String>> ->
        when (list.size) {
            0 -> core.say("You don't have permission for this.")
            1 -> then(list[0].first)
            else -> asking = Ask(list, then)
        }
    }) {
        core.companies().filter { c -> core.store.linkAccess(c)?.let { if (own) it.own(area) else it.edit(area) } == true }.map { it to core.store.get(Tables.company, it)?.name.orEmpty().ifBlank { "Company" } }
    }
}

fun Store.linkAccess(company: String) = link(company)?.accessRules()

/** What [query] says now, and again whenever one of [tables] changes. Null while it is still being looked up. */
@Composable
fun <R> load(vararg tables: String, key: Any? = null, query: (Core) -> R): State<R?> {
    val core = LocalCore.current
    return produceState<R?>(null, key) { core.store.watch(*tables, on = Dispatchers.IO) { runCatching { query(core) }.onFailure { core.say(Core.friendly(it)) } }.collect { r -> r.onSuccess { value = it } } }
}

/** The tabs with the open pages stacked on them. Only the top one is drawn; the others keep what was typed into them. */
@Composable
fun NavHost(nav: Nav, tabs: @Composable () -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    BackHandler(nav.stack.isNotEmpty()) { nav.back() }
    androidx.compose.runtime.LaunchedEffect(nav.stack.lastOrNull()?.id) { focus.clearFocus() }
    androidx.compose.ui.layout.Layout(content = {
        Box(Modifier.fillMaxSize()) { tabs() }
        nav.stack.forEach { page -> key(page.id) { Box(Modifier.fillMaxSize()) { page.content() } } }
    }) { layers, size ->
        val top = layers.last().measure(size)
        layout(size.maxWidth, size.maxHeight) { top.place(0, 0) }
    }
    val core = LocalCore.current
    nav.asking?.let { ask ->
        var picked by remember(ask) { mutableStateOf(ask.companies.firstOrNull { it.first == core.settings.now.company }?.first ?: ask.companies[0].first) }
        AlertDialog(
            onDismissRequest = { nav.asking = null },
            title = { Text("For which company?") },
            text = {
                Column {
                    ask.companies.forEach { (id, name) ->
                        Row(Modifier.fillMaxWidth().clickableRow { picked = id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(picked == id, { picked = id }); Text(name) }
                    }
                }
            },
            confirmButton = { TextButton({ nav.asking = null; core.settings.update { it.copy(company = picked) }; ask.then(picked) }) { Text("Next") } },
            dismissButton = { TextButton({ nav.asking = null }) { Text("Cancel") } },
        )
    }
}

@Composable
fun BarColors() = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

/** A page with a title and a back arrow. */
@Composable
fun PlainPage(title: String, actions: @Composable RowScope.() -> Unit = {}, fab: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val nav = LocalNav.current
    Scaffold(
        topBar = { TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = { IconButton({ nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }, actions = actions, colors = BarColors()) },
        floatingActionButton = fab, content = content,
    )
}

/** What the fields of a form share: whether anything was changed and whether everything typed can be read. */
@Stable
class Form {
    var changes by mutableIntStateOf(0)
        private set
    val wrong = mutableStateMapOf<String, Boolean>()
    val readable get() = wrong.none { it.value }
    fun touched() { changes++ }

    /** For a page that saves by itself: how many of the changes are stored, how to store them, and whether that can be done now. */
    private var stored by mutableIntStateOf(0)
    internal var saving: (() -> Unit)? = null
    internal var savable = true
    private val turn = Mutex()
    val dirty get() = changes > stored

    /** Stores what isn't stored yet. Anything that needs it in the books, like printing, calls this first. */
    suspend fun flush() = turn.withLock {
        val run = saving
        if (!dirty || run == null) return
        if (!savable || !readable) throw BookException("What you changed can't be saved yet. Check what is typed.")
        val now = changes
        withContext(Dispatchers.IO) { run() }
        stored = now
    }
}

@Composable
fun rememberForm() = remember { Form() }

/**
 * A form that fills the screen. With [auto] it saves by itself: a moment after a change, when it is left and when the app goes
 * to the background; [savable] says whether it can. [onSave] is then only for a button that does more than saving. With [keep]
 * leaving does what the button would, and there is no button. Otherwise it has a Save button, greyed out while [form] can't be
 * read or [ready] is false, and leaving with changes asks first.
 */
@Composable
fun FormPage(
    title: String, form: Form, onSave: (() -> Unit)?, ready: Boolean = true, saveLabel: String = "Save", onDelete: (() -> Unit)? = null, deleteText: String = "This can't be undone here.",
    actions: @Composable RowScope.() -> Unit = {}, onDiscard: () -> Unit = {}, auto: (() -> Unit)? = null, savable: Boolean = ready, keep: Boolean = false, content: @Composable ColumnScope.() -> Unit,
) {
    val nav = LocalNav.current
    var leaving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val core = LocalCore.current; val scope = rememberCoroutineScope()
    form.saving = auto; form.savable = savable
    val good = ready && form.readable
    val leave: () -> Unit = {
        if (auto != null) scope.launch { try { form.flush(); nav.back() } catch (e: CancellationException) { throw e } catch (e: Exception) { core.say(Core.friendly(e)); leaving = true } }
        else if (keep && form.changes > 0 && good) onSave!!()
        else if (form.changes > 0 && onSave != null) leaving = true else { onDiscard(); nav.back() }
    }
    if (auto != null) {
        LaunchedEffect(form.changes) {
            if (!form.dirty) return@LaunchedEffect
            delay(900)
            if (form.savable && form.readable) core.act<Unit> { form.flush() }
        }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (form.dirty && form.savable && form.readable) core.act<Unit> { form.flush() } }
    }
    BackHandler { leave() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = { IconButton(leave) { if (auto != null || keep) Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") else Icon(Icons.Filled.Close, "Close") } }, colors = BarColors(),
                actions = {
                    actions()
                    if (onDelete != null) IconButton({ deleting = true }) { Icon(Icons.Filled.Delete, "Delete", tint = MaterialTheme.colorScheme.error) }
                    if (onSave != null && !keep) Button(onSave, enabled = good, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 8.dp)) { Text(saveLabel) }
                },
            )
        },
    ) { pad -> Column(Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), content = content) }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false }, title = { Text(if (auto != null || keep) "This can't be saved yet" else "Leave without saving?") }, text = { Text(if (auto != null || keep) "Something is missing or can't be read. If you leave now, what you changed last is lost." else "What you changed here will be lost.") },
        confirmButton = { DialogButtonRow({ leaving = false; onDiscard(); nav.back() }, "Leave") { TextButton({ leaving = false }) { Text("Stay") } } },
    )
    if (deleting && onDelete != null) ConfirmDeleteDialog("Delete?", deleteText, { deleting = false; onDelete() }, { deleting = false })
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            if (title.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(bottom = 6.dp)); action() }
            content()
        }
    }
}

/** A solid, square, bright button. */
@Composable
fun BigButton(text: String, color: Color = MaterialTheme.colorScheme.secondary, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier, enabled, MaterialTheme.shapes.small, ButtonDefaults.buttonColors(containerColor = color, contentColor = if (color == MaterialTheme.colorScheme.primary) MaterialTheme.colorScheme.onPrimary else if (color == MaterialTheme.colorScheme.tertiary) MaterialTheme.colorScheme.onTertiary else if (color == MaterialTheme.colorScheme.error) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSecondary), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) { Text(text, maxLines = 1) }

@Composable
fun Loading() = Box(Modifier.fillMaxSize(), Alignment.Center) { Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
