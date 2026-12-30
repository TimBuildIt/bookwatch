package com.bookwatch.app.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bookwatch.shared.domain.addDays
import com.bookwatch.shared.domain.addMonths
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.Tables
import kotlinx.datetime.LocalDate

/** A way to sort a list. [bar] is what the slider at the side shows for a row. */
class SortBy<T>(val label: String, val descFirst: Boolean = false, val bar: (T) -> String?, val key: (T) -> Comparable<*>?)

/** A chip that narrows a list to what is picked. [all] says what a row has: nothing, one thing or several. */
class FilterBy<T>(val title: String, val searchable: Boolean, val all: (T) -> List<PickerOption>, @Suppress("unused") several: Unit)
fun <T> FilterBy(title: String, searchable: Boolean = true, of: (T) -> PickerOption?) = FilterBy<T>(title, searchable, { listOfNotNull(of(it)) }, Unit)
/** For a row that can be under several choices at once. */
fun <T> FilterByAny(title: String, searchable: Boolean = true, all: (T) -> List<PickerOption>) = FilterBy(title, searchable, all, Unit)

/**
 * The list every page uses, with everything CLAUDE.md asks of one: pull down for search and chips, long press to select,
 * a bar with the count and actions, + at the bottom right, and a slider for long lists.
 */
@Composable
fun <T : Any> ListPage(
    /** Null while loading. */
    items: List<T>?,
    key: String,
    noun: String,
    id: (T) -> String,
    text: (T) -> List<String?>,
    sorts: List<SortBy<T>>,
    modifier: Modifier = Modifier,
    company: ((T) -> String)? = null,
    date: ((T) -> String?)? = null,
    filters: List<FilterBy<T>> = emptyList(),
    onAdd: (() -> Unit)? = null,
    onDelete: ((List<T>) -> Unit)? = null,
    selectable: Boolean = onDelete != null,
    actions: @Composable RowScope.(List<T>, clear: () -> Unit) -> Unit = { _, _ -> },
    tools: ListTools = rememberListTools(key),
    empty: String = "Nothing here yet.",
    header: LazyListScope.(shown: List<T>, passes: (T) -> Boolean) -> Unit = { _, _ -> },
    /** Narrows the rows further without touching the header (the day picked on the calendar). */
    only: ((T) -> Boolean)? = null,
    /** The calendar page: chips always show, and an icon beside them opens the search. */
    pinned: Boolean = false,
    /** For trees: what the left and the right side of a row do. Without it both open the row. */
    onSide: ((T, right: Boolean) -> Unit)? = null,
    onOpen: (T) -> Unit = {},
    row: @Composable (T) -> Unit,
) {
    val selection = rememberListSelection(key)
    val state = rememberLazyListState()
    var sort by rememberSaveable(key) { mutableStateOf(sorts[0].label) }
    var desc by rememberSaveable(key) { mutableStateOf(sorts[0].descFirst) }
    var range by rememberSaveable(key) { mutableStateOf("") }
    var from by rememberSaveable(key) { mutableStateOf("") }
    var to by rememberSaveable(key) { mutableStateOf("") }
    var picks by rememberSaveable(key) { mutableStateOf(mapOf<String, List<String>>()) }
    val labels = remember { HashMap<String, PickerOption>() }
    var picking by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val names by load("company") { c -> c.companies().associateWith { c.store.get(Tables.company, it)?.name.orEmpty() } }

    val all = items.orEmpty()
    val chips = remember(names, filters, company) {
        (if (company != null && (names?.size ?: 0) > 1) listOf(FilterBy<T>("Company") { t -> company(t).let { PickerOption(it, names?.get(it) ?: "?") } }) else emptyList()) + filters
    }
    fun passes(t: T, upTo: Int): Boolean {
        if (!tools.matches(*text(t).toTypedArray())) return false
        if (date != null && (from.isNotEmpty() || to.isNotEmpty())) { val d = date(t) ?: return false; if (from.isNotEmpty() && d < from || to.isNotEmpty() && d > to) return false }
        return chips.take(upTo).all { f -> picks[f.title].isNullOrEmpty() || f.all(t).any { it.id in picks[f.title]!! } }
    }
    val by = sorts.firstOrNull { it.label == sort } ?: sorts[0]
    val shown = remember(all, tools.query, from, to, picks, by, desc, chips) {
        @Suppress("UNCHECKED_CAST")
        val order = Comparator<T> { a, b -> compareValues(by.key(a) as Comparable<Any>?, by.key(b) as Comparable<Any>?) }
        all.filter { passes(it, chips.size) }.sortedWith(if (desc) order.reversed() else order)
    }
    val rows = if (only == null) shown else shown.filter(only)
    val filtered = from.isNotEmpty() || to.isNotEmpty() || picks.any { it.value.isNotEmpty() }
    // Rows that went away (deleted, or synced away) can't stay selected.
    LaunchedEffect(all) { if (items != null && selection.active) selection.set(selection.ids.filter { i -> all.any { id(it) == i } }) }
    androidx.activity.compose.BackHandler(selection.active) { selection.clear() }

    val clear = { from = ""; to = ""; range = ""; picks = emptyMap() }
    val chipRow: @Composable RowScope.() -> Unit = {
                        if (date != null) FilterMenuChip("Date", RANGES, range.ifEmpty { null }, { r ->
                            range = r.orEmpty()
                            if (r == "pick") picking = true else { val (a, b) = rangeOf(r); from = a; to = b }
                        }, "Any date", searchable = false)
                        if (sorts.size > 1) SortChip(sorts.map { SortOption(it.label, it.label, it.descFirst) }, sort, desc, { sort = it.id; desc = it.descendingFirst }, { desc = !desc })
                        chips.forEachIndexed { i, f ->
                            // Only what occurs after the filters before this one, plus what is picked.
                            val picked = picks[f.title].orEmpty()
                            all.flatMap(f.all).forEach { labels[f.title + it.id] = it }
                            val options = (all.filter { passes(it, i) }.flatMap(f.all) + picked.mapNotNull { labels[f.title + it] }).distinctBy { it.id }.sortedBy { it.label.lowercase() }
                            MultiFilterChip(f.title, options, picked, f.searchable) { picks = picks + (f.title to it) }
                        }
    }

    Column(modifier.fillMaxSize()) {
        if (selection.active) {
            val chosen = shown.filter { selection.has(id(it)) }
            ListSelectionBar(selection.count, noun, selection::clear, { selection.addAll(rows.map(id)) }) {
                actions(chosen, selection::clear)
                if (onDelete != null) IconButton({ deleting = true }) { Icon(Icons.Filled.Delete, "Delete") }
            }
            if (deleting && onDelete != null) ConfirmDeleteDialog("Delete ${chosen.size} $noun?", "They're removed on every device.", { deleting = false; onDelete(chosen); selection.clear() }, { deleting = false })
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().pullToReveal(tools), state, contentPadding = PaddingValues(bottom = 88.dp)) {
                if (tools.shown) item("tools") { ListToolsPanel(tools, "Search $noun", filtered, clear) { if (!pinned) chipRow() } }
                if (pinned) item("chips") {
                    ChipRow(Modifier.padding(horizontal = 16.dp)) {
                        chipRow()
                        IconButton({ tools.shown = !tools.shown; if (!tools.shown) tools.query = "" }) { Icon(Icons.Filled.Search, "Search") }
                        if (filtered) IconButton(clear) { Icon(Icons.Filled.Close, "Clear filters") }
                    }
                }
                header(shown) { passes(it, chips.size) }
                if (items != null && rows.isEmpty()) item("empty") { Note(if (all.isEmpty()) empty else "Nothing matches.", Modifier.padding(24.dp)) }
                items(rows, key = { id(it) }) { t ->
                    val rowId = id(t)
                    Box(
                        Modifier.fillMaxWidth().background(if (selection.has(rowId)) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent)
                            .sideClickable(if (selectable) ({ selection.longPress(rowId) }) else null) { right -> if (selection.active) selection.tap(rowId, right, rows.map(id)) else if (onSide != null) onSide(t, right) else onOpen(t) },
                    ) { row(t) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            val bars = remember(rows, by) { rows.associate { id(it) to by.bar(it) } }
            FastScroller(state, Modifier.align(Alignment.CenterEnd)) { k -> bars[k] }
            if (onAdd != null && !selection.active) AddFab("Add", Modifier.align(Alignment.BottomEnd).padding(16.dp), onAdd)
        }
    }
    if (picking) DateRangeDialog(LocalDate.parse(from.ifEmpty { todayIso().take(8) + "01" }), LocalDate.parse(to.ifEmpty { todayIso() }), { a, b -> from = a.toString(); to = b.toString() }, { picking = false; if (from.isEmpty()) range = "" })
}

private val RANGES = listOf("month" to "This month", "last" to "Last month", "year" to "This year", "lastyear" to "Last year", "pick" to "Pick dates…").map { PickerOption(it.first, it.second) }
private fun rangeOf(r: String?): Pair<String, String> {
    val now = todayIso(); val month = now.take(8) + "01"; val year = now.take(4).toInt()
    return when (r) {
        "month" -> month to addDays(addMonths(month, 1), -1)
        "last" -> addMonths(month, -1) to addDays(month, -1)
        "year" -> "$year-01-01" to "$year-12-31"
        "lastyear" -> "${year - 1}-01-01" to "${year - 1}-12-31"
        else -> "" to ""
    }
}

/** A row: a colored edge, a title with a line under it, and something at the end. */
@Composable
fun ListRow(title: String, detail: String = "", end: String = "", endDetail: String = "", edge: Color? = null, endColor: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(edge ?: Color.Transparent))
        Column(Modifier.weight(1f).padding(start = 11.dp, top = 10.dp, bottom = 10.dp)) {
            Text(title.ifBlank { "—" }, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Note(detail)
        }
        Column(Modifier.padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), horizontalAlignment = Alignment.End) {
            if (end.isNotBlank()) Text(end, fontWeight = FontWeight.SemiBold, color = endColor, maxLines = 1)
            if (endDetail.isNotBlank()) Note(endDetail)
        }
    }
}
