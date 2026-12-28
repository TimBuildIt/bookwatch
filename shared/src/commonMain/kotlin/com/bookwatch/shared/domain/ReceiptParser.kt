package com.bookwatch.shared.domain

import com.bookwatch.shared.money.parseMoney
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One thing bought, as read from a receipt. */
@Serializable
data class ReceiptLine(val description: String, val amountCents: Long, val qty: Long = 1000, val partNumber: String = "", val itemId: String? = null, val categoryId: String? = null)

data class ReceiptGuess(val vendor: String, val date: String?, val totalCents: Long, val taxCents: Long, val lines: List<ReceiptLine>)

/**
 * Makes sense of the text on a receipt. It works for text read by the phone and by the server alike, and it is only
 * ever a suggestion: a person approves every receipt before it reaches the books.
 */
object ReceiptParser {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(lines: List<ReceiptLine>): String = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ReceiptLine.serializer()), lines)
    fun decode(text: String): List<ReceiptLine> =
        runCatching { json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ReceiptLine.serializer()), text) }.getOrDefault(emptyList())

    // "12.99", "$1,204.50", "5.00-", "12.99 T": an amount at the end of a line, maybe with a tax letter after it.
    private val AMOUNT = Regex("""(-?\$?\s?-?\d{1,3}(?:,\d{3})+\.\d{2}|-?\$?\s?-?\d+\.\d{2})(-?)\s*[A-Z*]{0,2}$""")
    private val TOTAL = Regex("""\b(grand\s*total|total\s*due|amount\s*due|balance\s*due|total\s*sale|order\s*total|invoice\s*total|total)\b""", RegexOption.IGNORE_CASE)
    private val NOT_TOTAL = Regex("""sub\s*-?\s*total|total\s*(tax|savings|items|discount|qty|units|gallons|number)|savings|points""", RegexOption.IGNORE_CASE)
    private val SUBTOTAL = Regex("""sub\s*-?\s*total""", RegexOption.IGNORE_CASE)
    private val TAX = Regex("""\b(sales\s*tax|tax|hst|gst|vat)\b""", RegexOption.IGNORE_CASE)
    private val NOT_TAX = Regex("""tax\s*(id|exempt|#|no)|taxable|before tax""", RegexOption.IGNORE_CASE)
    private val NOT_ITEM = Regex(
        """\b(total|subtotal|tax|change|cash|credit|debit|visa|mastercard|master card|amex|discover|tender|balance|payment|paid|amount|approval|auth|card|account|acct|invoice|date|due|savings|you saved|rounding|tip)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HEADER_NOISE = Regex("""^(receipt|invoice|welcome|thank you|customer copy|merchant copy|sales receipt|store|page|date|www\.|http|tel|phone|bill to|ship to|sold to)""", RegexOption.IGNORE_CASE)

    /** [suppliers] are names already in the books; one of those on the receipt beats any guess. [today] rejects dates in the future. */
    fun parse(text: String, suppliers: List<String>, today: String): ReceiptGuess {
        val rows = text.lines().map { it.replace('\t', ' ').replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        val total = total(rows)
        val tax = tax(rows).takeIf { total == 0L || it < total } ?: 0
        return ReceiptGuess(vendor(rows, suppliers), date(text, today), total, tax, items(rows, total))
    }

    private fun amount(row: String): Long? = AMOUNT.find(row)?.let { m ->
        val value = parseMoney(m.groupValues[1].replace(" ", "")) ?: return null
        if (m.groupValues[2] == "-") -value else value
    }

    /** The amount on this row, or alone on one of the next two (columns are often read one after the other). */
    private fun amountNear(rows: List<String>, i: Int): Long? =
        amount(rows[i]) ?: (1..2).firstNotNullOfOrNull { n -> rows.getOrNull(i + n)?.takeIf { AMOUNT.matchEntire(it) != null }?.let(::amount) }

    private fun total(rows: List<String>): Long {
        val hits = rows.indices.filter { TOTAL.containsMatchIn(rows[it]) && !NOT_TOTAL.containsMatchIn(rows[it]) }.mapNotNull { amountNear(rows, it) }
        // Several totals (before and after tax, card slip): the largest one is what was paid.
        hits.maxOrNull()?.takeIf { it > 0 }?.let { return it }
        return rows.filterNot { it.contains("change", true) || it.contains("cash", true) }.mapNotNull(::amount).maxOrNull()?.coerceAtLeast(0) ?: 0
    }

    private fun tax(rows: List<String>): Long =
        rows.indices.filter { TAX.containsMatchIn(rows[it]) && !NOT_TAX.containsMatchIn(rows[it]) && !SUBTOTAL.containsMatchIn(rows[it]) && !rows[it].contains("total", true) }
            .mapNotNull { amount(rows[it]) }.filter { it > 0 }.let { found -> if (found.size > 1 && found.dropLast(1).sum() == found.last()) found.last() else found.sum() }

    private fun vendor(rows: List<String>, suppliers: List<String>): String {
        fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val all = plain(rows.joinToString(""))
        suppliers.filter { plain(it).length >= 4 && plain(it) in all }.maxByOrNull { it.length }?.let { return it }
        return rows.take(8).firstOrNull { r -> r.count { it.isLetter() } >= 3 && !HEADER_NOISE.containsMatchIn(r) && amount(r) == null && r.count { it.isDigit() } < r.length / 2 }
            ?.trim('*', '-', '=', ' ')?.take(60).orEmpty()
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private fun date(text: String, today: String): String? {
        fun iso(y: Int, m: Int, d: Int): String? {
            val year = if (y < 100) 2000 + y else y
            val s = "$year-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
            return s.takeIf { isIsoDate(it) && it <= today && year >= 2000 }
        }
        val found = ArrayList<Pair<Int, String>>()
        Regex("""\b(20\d{2})[-/.](\d{1,2})[-/.](\d{1,2})\b""").findAll(text).forEach { m -> iso(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { found += m.range.first to it } }
        // US order; when that can't be a date, the other way around.
        Regex("""\b(\d{1,2})[-/.](\d{1,2})[-/.](\d{4}|\d{2})\b""").findAll(text).forEach { m ->
            val (a, b, y) = m.destructured
            (iso(y.toInt(), a.toInt(), b.toInt()) ?: iso(y.toInt(), b.toInt(), a.toInt()))?.let { found += m.range.first to it }
        }
        Regex("""\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(20\d{2})\b""", RegexOption.IGNORE_CASE).findAll(text).forEach { m ->
            iso(m.groupValues[3].toInt(), MONTHS.indexOf(m.groupValues[1].lowercase()) + 1, m.groupValues[2].toInt())?.let { found += m.range.first to it }
        }
        return found.minByOrNull { it.first }?.second
    }

    private val PART = Regex("""^([A-Z0-9][A-Z0-9-]{4,})\s+(?=.*[A-Za-z]{2})""")
    // "3 @ 4.98", "2 x 3.99", "4 EA", but not the size in "2X4X8".
    private val COUNT = Regex("""(?:^|\s)(\d{1,4})\s*(?:@\s*\$?[\d.]+|\s[xX]\s+\$?\d+\.\d{2}|EA\b)(?:\s*(?:/\s*)?EA\b)?""")

    private fun items(rows: List<String>, total: Long): List<ReceiptLine> {
        val end = rows.indexOfFirst { SUBTOTAL.containsMatchIn(it) }.takeIf { it > 0 }
            ?: rows.indexOfFirst { TOTAL.containsMatchIn(it) && !NOT_TOTAL.containsMatchIn(it) }.takeIf { it > 0 } ?: rows.size
        val out = ArrayList<ReceiptLine>()
        rows.take(end).forEachIndexed { i, row ->
            val m = AMOUNT.find(row) ?: return@forEachIndexed
            val cents = amount(row) ?: return@forEachIndexed
            if (NOT_ITEM.containsMatchIn(row) || cents == 0L || total > 0 && cents > total) return@forEachIndexed
            var name = row.substring(0, m.range.first).trim(' ', '$', '.', '-')
            val count = COUNT.find(row)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }
            name = name.replace(COUNT, " ").replace(Regex("\\s+"), " ").trim()
            // "2 @ 3.99    7.98" under the name of the thing.
            if (name.count { it.isLetter() } < 2) name = rows.getOrNull(i - 1)?.takeIf { amount(it) == null }.orEmpty()
            if (name.count { it.isLetter() } < 2) return@forEachIndexed
            val part = PART.find(name)?.groupValues?.get(1)?.takeIf { p -> p.any { it.isDigit() } }.orEmpty()
            out += ReceiptLine(name.removePrefix(part).trim().ifEmpty { name }.take(120), cents, (count ?: 1) * 1000, part)
        }
        return out.take(100)
    }
}
