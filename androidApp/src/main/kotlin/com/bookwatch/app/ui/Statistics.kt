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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import com.bookwatch.shared.time.formatHm
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** Chart colors that stay apart for color-blind eyes and against the page, in light and in dark. The web page uses the same. */
private class ChartColors(val income: Color, val spending: Color, val grid: Color, val axis: Color)
@Composable
private fun chartColors() = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) ChartColors(Color(0xFF257DE0), Color(0xFFF47230), Color(0xFFE7E7E7), Color(0xFFC2C2C2)) else ChartColors(Color(0xFF338CED), Color(0xFFE76624), Color(0xFF303030), Color(0xFF474747))

private class Month(val from: LocalDate, val income: Long, val spending: Long)
private class Sums(val money: MoneySummary, val months: List<Month>, val spendingBy: List<Pair<String, Long>>, val incomeBy: List<Pair<String, Long>>, val worked: kotlin.time.Duration, val earned: Long, val owed: Long, val owe: Long, val basis: String)
private const val NOW = 40

/** Home's statistics of a month or a year: income, spending, profit and hours, with charts. Swiping sideways goes back through earlier ones. */
@Composable
fun Statistics() {
    val core = LocalCore.current; val co = LocalCompanies.current; val scope = rememberCoroutineScope(); val context = androidx.compose.ui.platform.LocalContext.current
    var kind by remember { mutableStateOf(PeriodKind.Year) }
    var only by remember { mutableStateOf<String?>(null) }
    val years = rememberPagerState(NOW - 1) { NOW }; val months = rememberPagerState(NOW * 12 - 1) { NOW * 12 }
    val pager = if (kind == PeriodKind.Year) years else months; val last = pager.pageCount - 1
    val (from, to) = periodAt(core, kind, pager.currentPage - last)
    val companies = co.list.filter { (only == null || it.id == only) }.map { it.id }
    fun sums(c: Core, a: LocalDate, b: LocalDate): Sums {
        val list = companies.filter { c.can(it, Area.Money, false) }
        val (flows, tax) = c.reports.flows(list, a.toString(), b.toString()); val parties = c.store.of(Tables.party, list).associate { it.id to it.name }
        fun top(income: Boolean, by: (Flow) -> String) = flows.filter { it.income == income }.groupBy(by).map { (k, l) -> k to l.sumOf { it.cents } }.sortedByDescending { it.second }
        val sheet = c.time.timesheet(list, a, b, c.periods)
        return Sums(
            c.reports.summary(flows, tax), generateSequence(a) { it.plus(1, DateTimeUnit.MONTH) }.takeWhile { it < b }.map { m -> val key = m.toString().take(7); Month(m, flows.filter { it.income && it.date.startsWith(key) }.sumOf { it.cents }, flows.filter { !it.income && it.date.startsWith(key) }.sumOf { it.cents }) }.toList(),
            top(false) { it.category }, top(true) { f -> f.partyId?.let { parties[it] } ?: f.category }, sheet.worked(a, b), sheet.amount(a, b) ?: 0, c.reports.open(list, DocType.INVOICE).sumOf { it.second }, c.reports.open(list, DocType.BILL).sumOf { it.second }, c.reports.basis(list),
        )
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Statistics", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton({
            core.act({ i: android.content.Intent -> context.startActivity(i) }) {
                val s = sums(core, from, to)
                // A name that starts like a formula would run in a spreadsheet, so it gets a quote in front.
                fun q(v: String) = "\"" + (if (v.firstOrNull() in listOf('=', '+', '-', '@')) "'$v" else v).replace("\"", "\"\"") + "\""
                fun n(v: Long) = formatDecimal(v, 2, 2)
                val text = (listOf("Kind,Name,Amount") + s.incomeBy.map { "Income,${q(it.first)},${n(it.second)}" } + s.spendingBy.map { "Spending,${q(it.first)},${n(it.second)}" } + "Result,Profit,${n(s.money.profit)}" + "Owed on,Sales tax,${n(s.money.salesTax)}").joinToString("\r\n")
                core.reader.openWith("BookWatch ${periodTitle(kind, from, to)}.csv", "text/csv", text.encodeToByteArray(), true)
            }
            }) { Text("CSV") }
        }
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Earlier") }
                Text(periodTitle(kind, from, to), Modifier.weight(1f), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                IconButton({ scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, enabled = pager.currentPage < last) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Later") }
                listOf(PeriodKind.Month, PeriodKind.Year).forEach { k -> FilterChip(kind == k, { kind = k }, { Text(k.name) }, Modifier.padding(start = 4.dp)) }
            }
            if (co.several) ChipRow { FilterMenuChip("Company", co.list.map { PickerOption(it.id, it.name) }, only, { only = it }, "All companies") }
            key(kind) {
                HorizontalPager(pager, Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, pageSpacing = 12.dp, flingBehavior = rememberPeriodFling(pager, kind)) { page ->
                    val (a, b) = periodAt(core, kind, page - last)
                    val s by load("txn", "txn_split", "document", "line", "category", "party", "time_entry", "time_pause", "company", "_link", key = a to companies) { sums(it, a, b) }
                    // As tall as what comes, about, so the page doesn't jump while it is worked out.
                    val v = s ?: return@HorizontalPager Box(Modifier.fillMaxWidth().height(700.dp)) { Loading() }
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Tiles(Tile(co.cash(v.money.income), "Income"), Tile(co.cash(v.money.spending), "Spending"), Tile(co.cash(v.money.profit), if (v.money.profit < 0) "Loss" else "Profit", v.money.profit < 0), Tile(co.cash(v.money.salesTax), "Sales tax"), Tile(v.worked.formatHm(), "Worked"), Tile(co.cash(v.earned), "Worth of work"), Tile(co.cash(v.owed), "Customers owe us"), Tile(co.cash(v.owe), "We owe suppliers"))
                        if (kind == PeriodKind.Year) Section("Per month") { MonthChart(v.months) }
                        Section("Where the money went") { Bars(v.spendingBy, chartColors().spending) }
                        Section("Where it came from") { Bars(v.incomeBy, chartColors().income) }
                        Note(v.basis, Modifier.padding(8.dp))
                    }
                }
            }
        }
    }
}

/** Income and spending side by side for each month. Tapping a month shows its numbers. */
@Composable
private fun MonthChart(months: List<Month>) {
    val co = LocalCompanies.current; val colors = chartColors(); val measure = rememberTextMeasurer()
    val small = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant); val mark = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    var picked by remember(months) { mutableStateOf<Int?>(null) }; var table by remember { mutableStateOf(false) }
    @Composable fun legend(c: Color, t: String) = Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(10.dp).background(c)); Note(t, Modifier.padding(start = 4.dp, end = 12.dp)) }
    Row { legend(colors.income, "Income"); legend(colors.spending, "Spending") }
    val max = months.maxOf { maxOf(it.income, it.spending, 1L) }.toFloat()
    // Round steps with at most five lines.
    val step = (generateSequence(100L) { it * 10 }.takeWhile { it <= max * 10 }.flatMap { sequenceOf(it, it * 2, it * 5) }.firstOrNull { max / it <= 5 } ?: 100L)
    Canvas(
        Modifier.fillMaxWidth().height(200.dp).padding(top = 8.dp).semantics { contentDescription = "Income and spending per month" }.pointerInput(months) {
            detectTapGestures { p -> val left = 46.dp.toPx(); val i = ((p.x - left) / ((size.width - left) / months.size)).toInt(); picked = i.takeIf { p.x > left && it in months.indices && it != picked } }
        },
    ) {
        val left = 46.dp.toPx(); val base = size.height - 20.dp.toPx(); val slot = (size.width - left) / months.size
        fun y(v: Float) = base - v / max * (base - 6.dp.toPx())
        var v = 0L
        while (v <= max) {
            drawLine(if (v == 0L) colors.axis else colors.grid, Offset(left, y(v.toFloat())), Offset(size.width, y(v.toFloat())), 1.dp.toPx())
            val t = measure.measure(short(v), small); drawText(t, topLeft = Offset(left - t.size.width - 6.dp.toPx(), y(v.toFloat()) - t.size.height / 2)); v += step
        }
        val gap = 2.dp.toPx(); val w = ((slot - 6.dp.toPx() - gap) / 2).coerceIn(2.dp.toPx(), 16.dp.toPx())
        months.forEachIndexed { i, m ->
            val x = left + slot * i + (slot - 2 * w - gap) / 2
            if (picked == i) drawRect(mark, Offset(left + slot * i, 0f), Size(slot, size.height))
            fun bar(at: Float, value: Long, c: Color) { if (value > 0) { val r = CornerRadius(minOf(4.dp.toPx(), w / 2)); drawPath(Path().apply { addRoundRect(RoundRect(Rect(at, y(value.toFloat()), at + w, base), r, r, CornerRadius.Zero, CornerRadius.Zero)) }, c) } }
            bar(x, m.income, colors.income); bar(x + w + gap, m.spending, colors.spending)
            val t = measure.measure(Fmt.monthShort(m.from).take(if (slot < 26.dp.toPx()) 1 else 3), small); drawText(t, topLeft = Offset(left + slot * i + (slot - t.size.width) / 2, base + 4.dp.toPx()))
        }
    }
    val m = picked?.let(months::getOrNull)
    Note(if (m == null) "Tap a month for its numbers." else "${Fmt.monthYear(m.from)}: income ${co.cash(m.income)}, spending ${co.cash(m.spending)}, left ${co.cash(m.income - m.spending)}", Modifier.padding(top = 4.dp))
    TextButton({ table = !table }) { Text(if (table) "Hide table" else "As a table") }
    if (table) months.forEach { r -> Row(Modifier.fillMaxWidth()) { Text(Fmt.monthShort(r.from), Modifier.weight(0.6f)); listOf(r.income, r.spending, r.income - r.spending).forEach { Text(co.cash(it), Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall) } } }
}
private fun short(cents: Long): String = (cents / 100).let { d -> if (d >= 1_000_000) "${d / 100_000 / 10.0}M" else if (d >= 10_000 || d >= 1000 && d % 1000 == 0L) "${d / 1000}k" else "$d" }

/** Amounts by name, largest first; what doesn't fit is added up at the end. */
@Composable
private fun Bars(list: List<Pair<String, Long>>, color: Color) {
    val co = LocalCompanies.current; val rest = list.drop(9).sumOf { it.second }
    val top = list.take(9) + if (rest != 0L) listOf("Everything else" to rest) else emptyList()
    if (top.isEmpty()) return Note("Nothing in this period.")
    val max = top.maxOf { it.second }.coerceAtLeast(1)
    top.forEach { (name, cents) ->
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) { Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Text(co.cash(cents), style = MaterialTheme.typography.bodyMedium) }
        Box(Modifier.fillMaxWidth((cents.toFloat() / max).coerceIn(0.004f, 1f)).height(10.dp).background(color, androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)))
    }
}
