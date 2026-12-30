package com.bookwatch.shared.domain

import com.bookwatch.shared.money.lineAmount
import com.bookwatch.shared.money.parseDecimal
import com.bookwatch.shared.money.parseMoney
import com.bookwatch.shared.schema.TxnType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One thing on a receipt. [amountCents] is for all of [qty]. */
@Serializable
data class ReceiptLine(
    val description: String, val amountCents: Long, val qty: Long = 1000, val partNumber: String = "", val itemId: String? = null, val categoryId: String? = null,
    val poNumber: String = "", val assetId: String? = null, val projectId: String? = null,
)

object ReceiptKind { const val RECEIPT = "receipt"; const val INVOICE = "invoice"; const val CHECK = "check" }

/**
 * [vendor] is the other side: who was paid, or who paid. [direction] is a [TxnType], or empty when the paper doesn't say
 * which way the money went; then [payer] and [payee] are what it does say. A refund has a total below zero.
 */
data class ReceiptGuess(
    val vendor: String, val date: String?, val totalCents: Long, val taxCents: Long, val lines: List<ReceiptLine>,
    val direction: String = TxnType.EXPENSE, val kind: String = ReceiptKind.RECEIPT, val payer: String = "", val payee: String = "",
    val checkNumber: String = "", val theirNumber: String = "", val poNumber: String = "", val memo: String = "",
)

/**
 * Makes sense of the text on a receipt, invoice or check. It works for text read by the phone and by the server alike,
 * and it is only ever a suggestion: a person approves everything before it reaches the books.
 */
object ReceiptParser {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(lines: List<ReceiptLine>): String = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ReceiptLine.serializer()), lines)
    fun decode(text: String): List<ReceiptLine> =
        runCatching { json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ReceiptLine.serializer()), text) }.getOrDefault(emptyList())

    private fun any(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    // "12.99", "$1,204.50", "5.00-", "12.99 T": an amount at the end of a line, maybe with a tax letter after it.
    private val AMOUNT = Regex("""(-?\$?\s?-?\d{1,3}(?:,\d{3})+\.\d{2}|-?\$?\s?-?\d+\.\d{2})(-?)\s*(?:USD|[A-Z*]{0,2})$""")
    private val TOTAL = any("""\b(grand\s*total|total\s*due|amount\s*due|balance\s*due|total\s*sale|order\s*total|invoice\s*total|refund\s*amount|amount\s*refunded|total)\b""")
    private val NOT_TOTAL = any("""sub\s*-?\s*total|item\s*total|total\s*(tax|savings|items|discount|qty|units|gallons|number)|savings|points""")
    private val SUBTOTAL = any("""sub\s*-?\s*total""")
    private val TAX = any("""\b(sales\s*tax|tax|hst|gst|vat)\b""")
    private val NOT_TAX = any("""tax\s*(id|exempt|#|no)|taxable|before tax""")
    private val REFUND = any("""\brefund(ed)?\s*(total|amount)|total\s*refund|amount\s*refunded|^\W*(refund|return)\W*$|\brefund\s*receipt|return\s*receipt""")
    private val NOT_ITEM = any(
        """\b(total|subtotal|tax|visa|mastercard|master card|amex|american express|discover|tender|approval|auth|you saved)\b|""" +
            """^\W*(change|cash|credit|debit|balance|payment|paid|amount|card|gift card|account|acct|invoice|date|due|savings|rounding|tip|price\s*/)\b""",
    )
    private val HEADER_NOISE = any("""^(receipt|invoice|welcome|thank you|customer copy|merchant copy|sales receipt|store|page|date|www\.|http|tel|phone|bill(ed)? to|ship(ped)? to|sold to|order (confirmation|details|number)|from:?$|to:?$)""")

    /**
     * [suppliers] are names already in the books; one of those on the paper beats any guess. [today] rejects dates in the
     * future. [us] are our own names, which tell money coming in from money going out.
     */
    fun parse(text: String, suppliers: List<String>, today: String, us: List<String> = emptyList()): ReceiptGuess {
        val rows = text.lines().map { it.replace('\t', ' ').replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        check(rows, text, today, us)?.let { return it }
        val refund = rows.any { REFUND.containsMatchIn(it) }
        val total = total(rows, refund)
        val tax = tax(rows).takeIf { total == 0L || it < kotlin.math.abs(total) } ?: 0
        val items = items(rows, total)
        val billTo = rows.indexOfFirst { BILL_TO.containsMatchIn(it) }
        val kind = if (billTo >= 0 || rows.any { INVOICE.containsMatchIn(it) }) ReceiptKind.INVOICE else ReceiptKind.RECEIPT
        val customer = if (total < 0) null else paidUs(rows, billTo, us)
        return ReceiptGuess(
            customer ?: vendor(rows, suppliers, us), date(text, today), total, if (total < 0) -tax else tax, items,
            if (customer == null) TxnType.EXPENSE else TxnType.INCOME, kind,
            theirNumber = NUMBER.firstNotNullOfOrNull { r -> rows.firstNotNullOfOrNull { r.find(it)?.groupValues?.get(1) } }.orEmpty().take(40),
            poNumber = rows.firstNotNullOfOrNull { PO.find(it)?.groupValues?.get(1) }.orEmpty().take(40),
        )
    }

    // ---- Names

    private val SUFFIX = Regex(""" (llc|inc|co|corp|ltd|company|incorporated)$""")
    /** A name in capitals the way a person would write it: "MARIA GARCIA" is Maria Garcia, while "IBM" and "J & R" stay. */
    fun proper(name: String): String {
        if (name.any(Char::isLowerCase) || name.count(Char::isLetter) <= 4) return name
        return name.split(' ').joinToString(" ") { w -> if (w.none { it in "AEIOUY" }) w else w.lowercase().replaceFirstChar(Char::uppercase) }
    }

    private fun words(s: String) = s.lowercase().replace("'", "").replace("’", "").replace(Regex("[^a-z0-9]+"), " ").trim()
    private fun plain(s: String): String { var w = words(s).removePrefix("the "); while (SUFFIX.containsMatchIn(w)) w = w.replace(SUFFIX, ""); return w }

    /** The same name, allowing for "LLC", punctuation and a misread letter in a longer one. */
    fun sameName(a: String, b: String): Boolean {
        val x = plain(a).replace(" ", ""); val y = plain(b).replace(" ", "")
        if (x.isEmpty() || y.isEmpty()) return false
        return x == y || minOf(x.length, y.length) >= 6 && distance(x, y) <= maxOf(x.length, y.length) / 6
    }

    private fun distance(a: String, b: String): Int {
        var before = IntArray(b.length + 1) { it }
        a.forEachIndexed { i, c ->
            val now = IntArray(b.length + 1); now[0] = i + 1
            b.forEachIndexed { j, d -> now[j + 1] = minOf(now[j] + 1, before[j + 1] + 1, before[j] + if (c == d) 0 else 1) }
            before = now
        }
        return before[b.length]
    }

    private fun isUs(row: String, us: List<String>) = us.any { n -> plain(n).let { it.length >= 3 && it != "personal" && " $it " in " ${words(row)} " } || sameName(row, n) }

    private fun vendor(rows: List<String>, suppliers: List<String>, us: List<String>): String {
        fun squeezed(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val all = squeezed(rows.joinToString(""))
        suppliers.filter { squeezed(it).length >= 4 && squeezed(it) in all }.maxByOrNull { it.length }?.let { return it }
        return rows.take(8).firstOrNull { r -> isName(r) && !isUs(r, us) }?.trim('*', '-', '=', ' ')?.take(60).orEmpty()
    }

    private fun isName(r: String) = r.count { it.isLetter() } >= 3 && !HEADER_NOISE.containsMatchIn(r) && amount(r) == null && r.count { it.isDigit() } < r.length / 2

    // ---- Which way the money went

    private val BILL_TO = any("""^(bill(ed)?|sold|invoiced?)\s*to\b|^customer\s*:""")
    private val INVOICE = any("""\binvoice\b""")
    private val GOT = any("""\b(?:payment\s+received\s+from|received\s+(?:a\s+)?payment\b.*?\bfrom|received\s+(?:\$[\d,.]+\s+)?from|payment\s+from)\s*:?\s*(.*)""")
    private val SENT_US = any("""^(.+?)\s+(?:has\s+)?(?:sent|paid)\s+you\b""")

    /** Who paid us, when this is money coming in: our own invoice, or a notice that someone paid. */
    private fun paidUs(rows: List<String>, billTo: Int, us: List<String>): String? {
        rows.forEachIndexed { i, r ->
            SENT_US.find(r)?.let { return it.groupValues[1].takeLast(60) }
            GOT.find(r)?.let { m ->
                val name = m.groupValues[1].replace(any("""\s+(for|on|of|in)\b.*|\s*\$.*"""), "").trim(' ', '.', ',', ':').ifEmpty { rows.getOrNull(i + 1).orEmpty() }
                if (name.count(Char::isLetter) >= 3) return name.take(60).takeUnless { isUs(it, us) }
            }
        }
        if (billTo < 0) return null
        val after = listOf(rows[billTo].replace(BILL_TO, "").trim(' ', ':')) + rows.drop(billTo + 1).take(2)
        if (after.any { isUs(it, us) } || rows.take(billTo).take(8).none { isUs(it, us) }) return null
        val name = after.firstOrNull { it.count(Char::isLetter) >= 3 && !any("""^(ship|sold|bill)(ped|ed)?\s*to""").containsMatchIn(it) } ?: return null
        // "Bill to" and "Ship to" next to each other come out as one row with the name twice.
        val w = name.split(' ')
        return (if (w.size % 2 == 0 && w.take(w.size / 2) == w.drop(w.size / 2)) w.take(w.size / 2).joinToString(" ") else name).take(60)
    }

    // ---- Checks

    private val ORDER_OF = any("""^.*?(?:\border\s*of\b|\bpay\s*to\s*the\b(?!.*order\s*of))[\s:.]*""")
    private val HUNDREDTHS = any("""(\d{2}|\bno|\bxx)\s*/\s*(?:100|xx)\b""")
    private val DOLLARS = any("""\bdollars\b""")
    private val MEMO = any("""^(?:memo|for|re)\b(?!\s*deposit)[\s:._-]*(.*)""")
    private val FIGURE = Regex("""\$?\s*\*{0,6}\s*(\d{1,3}(?:,\d{3})+\.\d{2}|\d+\.\d{2})\b""")

    private fun check(rows: List<String>, text: String, today: String, us: List<String>): ReceiptGuess? {
        val order = rows.indexOfLast { ORDER_OF.containsMatchIn(it) }
        val written = rows.indexOfFirst { HUNDREDTHS.containsMatchIn(it) }.takeIf { it >= 0 } ?: rows.indexOfFirst { DOLLARS.containsMatchIn(it) }
        val micr = rows.indexOfLast { r -> Regex("""\d{9}""").findAll(r.replace(" ", "")).any { isRouting(it.value) } }
        if (order < 0) { if (micr < 0 || written < 0 || !HUNDREDTHS.containsMatchIn(rows[written])) return null } else if (written < 0 && micr < 0) return null

        fun name(s: String) = s.replace(FIGURE, "").replace(Regex("""[$*_|]+"""), " ").replace(Regex("\\s+"), " ").trim(' ', '.', ',', ':', '-')
        fun isPayee(i: Int) = i in rows.indices && i != written && i != micr && name(rows[i]).let { n -> n.count(Char::isLetter) >= 3 && !any("""^(date|pay|memo|for|dollars|void)\b""").containsMatchIn(n) }
        val payee = if (order < 0) "" else name(rows[order].replace(ORDER_OF, "")).takeIf { it.count(Char::isLetter) >= 3 }
            ?: listOf(order + 1, order - 1).firstOrNull(::isPayee)?.let { name(rows[it]) }.orEmpty()
        val top = rows.take(if (order > 0) order else written.coerceAtLeast(0))
        val payerRow = top.firstOrNull { r -> isName(r) && name(r) != payee && !any("""\bpay\b|\bdate\b|\bcheck\s*(no|number|#)""").containsMatchIn(r) }.orEmpty()
        val payer = payerRow.replace(Regex("""\s+(?:No\.?\s*|#\s*)?\d{2,}(?:[-/]\d+)*$"""), "").trim(' ', '.', ',', '*').take(60)

        val digits = if (micr < 0) emptyList() else Regex("""\d+""").findAll(rows[micr]).map { it.value.trimStart('0') }.toList()
        val ends = top.take(4).mapNotNull { Regex("""(?:^|\s|#)(\d{3,6})$""").find(it)?.groupValues?.get(1) }
        val number = ends.firstOrNull { it.trimStart('0') in digits }
            ?: rows.firstNotNullOfOrNull { any("""\bcheck\s*(?:no|number|#)?[\s.:#]*(\d{2,8})\b""").find(it)?.groupValues?.get(1) } ?: ends.firstOrNull().orEmpty()

        // The box with the figures; when it couldn't be read, the amount in words.
        val near = (if (order >= 0) (order - 1..order + 2) else (written - 2..written + 1)).filter { it in rows.indices && it != micr }
        val cents = near.firstNotNullOfOrNull { i -> FIGURE.find(rows[i])?.let { parseMoney(it.groupValues[1]) } }?.takeIf { it > 0 } ?: written.takeIf { it >= 0 }?.let { spelled(rows[it]) }
            ?: rows.firstNotNullOfOrNull { r -> FIGURE.find(r)?.let { parseMoney(it.groupValues[1]) } } ?: 0
        val memo = rows.drop(maxOf(order, 0) + 1).firstNotNullOfOrNull { MEMO.find(it)?.groupValues?.get(1) }?.trim(' ', '_', '.', '-').orEmpty().take(120)

        val toUs = isUs(payee, us); val fromUs = !toUs && (isUs(payer, us) || top.any { isUs(it, us) })
        val direction = if (toUs) TxnType.INCOME else if (fromUs) TxnType.EXPENSE else ""
        return ReceiptGuess(
            if (toUs) payer else if (fromUs) payee else payer.ifEmpty { payee }, date(text, today), cents, 0, emptyList(), direction, ReceiptKind.CHECK, payer, payee.take(60), number, memo = memo,
            poNumber = PO.find(memo)?.groupValues?.get(1).orEmpty(),
        )
    }

    /** Bank routing numbers check themselves, which tells them from any other nine digits. */
    private fun isRouting(s: String): Boolean {
        val d = s.map { it - '0' }
        return s.take(2).toInt().let { it in 1..12 || it in 21..32 || it in 61..72 } && (3 * (d[0] + d[3] + d[6]) + 7 * (d[1] + d[4] + d[7]) + d[2] + d[5] + d[8]) % 10 == 0
    }

    private val SMALL = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    ).withIndex().associate { it.value to it.index.toLong() } + listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").withIndex().associate { it.value to (it.index + 2) * 10L }

    /** "One thousand two hundred fifty and 00/100" in cents; null when a word isn't a number. */
    private fun spelled(row: String): Long? {
        val part = HUNDREDTHS.find(row)
        val cents = part?.groupValues?.get(1)?.toLongOrNull() ?: 0
        var sum = 0L; var group = 0L; var any = false
        (if (part == null) row.replace(any("""\bdollars\b.*"""), "") else row.substring(0, part.range.first)).lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }.forEach { w ->
            when (w) {
                "and", "exactly", "only", "pay", "dollars" -> return@forEach
                "hundred" -> group = maxOf(group, 1) * 100
                "thousand" -> { sum += maxOf(group, 1) * 1000; group = 0 }
                else -> group += SMALL[w] ?: return null
            }
            any = true
        }
        return if (any) (sum + group) * 100 + cents else null
    }

    // ---- Amounts, numbers and dates

    private val PO = any("""\b(?:p\.?\s?o\.?|purchase\s*order)\s*(?:no\.?|number|num|#)?\s*[:.#]?\s*(?!box)([A-Z0-9][A-Z0-9/-]*\d[A-Z0-9/-]*|\d+)\b(?!.*\bbox\b)""")
    private val NUMBER = listOf(
        any("""\binvoice\s*(?:no\.?|number|num|#|id)?\s*[:.#]?\s*([A-Z0-9-]*\d[A-Z0-9-]*)\b(?![/.]\d)"""), any("""\border\s*(?:no\.?|number|num|#|id)\s*[:.#]?\s*([A-Z0-9-]*\d[A-Z0-9-]*)\b"""),
        any("""\b(?:receipt|transaction|trans)\s*(?:no\.?|number|num|#|id)\s*[:.#]?\s*([A-Z0-9-]*\d[A-Z0-9-]*)\b"""),
    )

    private fun amount(row: String): Long? = AMOUNT.find(row)?.let { m ->
        val value = parseMoney(m.groupValues[1].replace(" ", "")) ?: return null
        if (m.groupValues[2] == "-") -value else value
    }

    /** The amount on this row, or alone on one of the next two (columns are often read one after the other). */
    private fun amountNear(rows: List<String>, i: Int): Long? =
        amount(rows[i]) ?: (1..2).firstNotNullOfOrNull { n -> rows.getOrNull(i + n)?.takeIf { AMOUNT.matchEntire(it) != null }?.let(::amount) }

    private fun total(rows: List<String>, refund: Boolean): Long {
        val hits = rows.indices.filter { TOTAL.containsMatchIn(rows[it]) && !NOT_TOTAL.containsMatchIn(rows[it]) }.mapNotNull { amountNear(rows, it) }
        // Several totals (before and after tax, card slip): the largest one is what was paid.
        hits.maxOrNull()?.takeIf { it > 0 }?.let { return if (refund) -it else it }
        hits.minOrNull()?.takeIf { it < 0 }?.let { return it }
        return (rows.filterNot { it.contains("change", true) || it.contains("cash", true) }.mapNotNull(::amount).maxOrNull()?.coerceAtLeast(0) ?: 0) * if (refund) -1 else 1
    }

    private fun tax(rows: List<String>): Long =
        rows.indices.filter { TAX.containsMatchIn(rows[it]) && !NOT_TAX.containsMatchIn(rows[it]) && !SUBTOTAL.containsMatchIn(rows[it]) && !rows[it].contains("total", true) }
            .mapNotNull { amount(rows[it])?.let { n -> kotlin.math.abs(n) } }.filter { it > 0 }.let { found -> if (found.size > 1 && found.dropLast(1).sum() == found.last()) found.last() else found.sum() }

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

    // ---- Items

    private val PART = Regex("""^([A-Z0-9][A-Z0-9-]{4,})\s+(?=.*[A-Za-z]{2})""")
    private val PART_INSIDE = Regex("""^(?=.*\d)(?=.*[A-Z])[A-Z0-9][A-Z0-9-]{5,}$""")
    private val PART_LABEL = any("""\(?\b(?:part|item|sku|mpn|model|upc|mfg|cat(?:alog)?)\s*(?:id|no|number|num|#)?\.?\s*[:#]\s*([A-Z0-9./-]*\d[A-Z0-9./-]*)\)?""")
    /** "2X4X8", "1/2": a size, not a part number. */
    private val SIZE = Regex("""^\d+(?:[Xx/.-]\d+)*(?:[Xx]\d+)[A-Za-z]{0,2}$""")
    // "3 @ 4.98", "2 x 3.99", "4 EA", but not the size in "2X4X8".
    private val COUNT = Regex("""(?:^|\s)(\d{1,4})\s*(?:@\s*\$?[\d.]+|\s[xX]\s+\$?\d+\.\d{2}|EA\b)(?:\s*(?:/\s*)?EA\b)?""")
    private val QTY = any("""\b(?:qty|quantity)\s*[:.]?\s*(\d{1,4})\b""")
    private val EACH = any("""(?:^|\s)\$?(\d[\d,]*\.\d{2,4})(?:\s*/?\s*(?:ea|each|usd))?$""")
    private val LABEL = any("""^\W*(item\s*(id|number|no|price|#)|part\s*(no|number|#|:)|qty|quantity|sku|mpn|model|upc|condition|colou?r|price|unit price|each|estimated|returns?|ships?|shipped|tracking|us)\b""")

    private fun items(rows: List<String>, total: Long): List<ReceiptLine> {
        val end = rows.indexOfFirst { SUBTOTAL.containsMatchIn(it) }.takeIf { it > 0 }
            ?: rows.indexOfFirst { TOTAL.containsMatchIn(it) && !NOT_TOTAL.containsMatchIn(it) }.takeIf { it > 0 } ?: rows.size
        // A column of quantities: then a number in front of a name is how many.
        val counted = rows.any { any("""\b(qty|quantity)\b""").containsMatchIn(it) && any("""\b(desc|item|part|price|amount)""").containsMatchIn(it) }
        val out = ArrayList<ReceiptLine>()
        val taken = HashSet<Int>()
        rows.take(end).forEachIndexed { i, row ->
            val m = AMOUNT.find(row)
            if (m == null) {
                // "Item number: 1234" right under the thing it belongs to.
                val last = out.lastOrNull()
                if (last != null && last.partNumber.isEmpty() && i - 1 in taken) PART_LABEL.find(row)?.let { out[out.lastIndex] = last.copy(partNumber = it.groupValues[1]); taken += i }
                return@forEachIndexed
            }
            val cents = amount(row) ?: return@forEachIndexed
            if (NOT_ITEM.containsMatchIn(row) || cents == 0L || total > 0 && cents > total) return@forEachIndexed
            var name = row.substring(0, m.range.first).replace(any("""\bUSD?\s*$"""), "").trim(' ', '$', '.', '-')
            var qty = (COUNT.find(row) ?: QTY.find(row))?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)
            var part = PART_LABEL.find(name)?.groupValues?.get(1).orEmpty()
            name = name.replace(PART_LABEL, " ").replace(QTY, " ").replace(COUNT, " ").replace(Regex("\\s+"), " ").trim()
            // "2 FL3Z-10346 Alternator 89.99 179.98": the price of one, and what makes it come out is how many.
            EACH.find(name)?.let { e ->
                val each = parseDecimal(e.groupValues[1], 4) ?: return@let
                name = name.substring(0, e.range.first).replace(any("""\bUSD?\s*$"""), "").trim(' ', '$')
                fun fits(q: Long) = q > 0 && kotlin.math.abs(lineAmount(q, each) - kotlin.math.abs(cents)) <= 1
                val decimal = EACH.find(name)?.takeIf { d -> parseDecimal(d.groupValues[1], 3)?.let(::fits) == true }
                val words = name.split(' ')
                val at = words.indexOfFirst { w -> w.length <= 4 && w.toLongOrNull()?.let { fits(it * 1000) } == true }
                if (decimal != null) { qty = parseDecimal(decimal.groupValues[1], 3); name = name.substring(0, decimal.range.first) }
                else if (at >= 0) { qty = words[at].toLong() * 1000; name = words.filterIndexed { n, w -> n != at && !(at == 1 && n == 0 && w.toIntOrNull() != null) }.joinToString(" ") }
            }
            if (counted && qty == null) Regex("""^(\d{1,3})\s+(?=\S)""").find(name)?.let { qty = it.groupValues[1].toLong() * 1000; name = name.substring(it.range.last + 1) }
            name = name.replace(any("""^(ea|each|pcs?)\b\s*|\s+(ea|each|pcs?)$"""), "").trim()
            var from = i
            if (name.count { it.isLetter() } < 2 || LABEL.containsMatchIn(name)) {
                // The price stands under the name, maybe with the quantity and number in between.
                var j = i - 1
                while (j > i - 6 && j >= 0 && amount(rows[j]) == null && LABEL.containsMatchIn(rows[j])) {
                    if (qty == null) qty = QTY.find(rows[j])?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)
                    if (part.isEmpty()) part = PART_LABEL.find(rows[j])?.groupValues?.get(1).orEmpty()
                    j--
                }
                name = rows.getOrNull(j)?.takeIf { amount(it) == null && j !in taken }.orEmpty()
                from = j
            }
            if (name.count { it.isLetter() } < 2) return@forEachIndexed
            if (part.isEmpty()) {
                val first = PART.find(name)?.groupValues?.get(1)?.takeIf { p -> p.any { it.isDigit() } && !SIZE.matches(p) }
                if (first != null) { part = first; name = name.removePrefix(first).trim() }
                else name.split(' ').filter { PART_INSIDE.matches(it) && !SIZE.matches(it) }.singleOrNull()?.let { part = it; name = name.removeSuffix(" $it") }
            }
            taken += from; taken += i
            out += ReceiptLine(name.trim(' ', '-', ',', ':', '(').take(160), cents, qty ?: 1000, part)
        }
        return out.take(100)
    }

    /** What was bought, in a few words: "Alternator, Serpentine belt and 2 more". The dearest things come first. */
    fun summary(lines: List<Pair<String, Long>>): String {
        val names = lines.filter { it.second >= 0 }.sortedByDescending { it.second }.map { short(it.first) }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        if (names.isEmpty()) return ""
        val shown = ArrayList<String>()
        for (n in names) if (shown.isEmpty() || shown.size < 3 && shown.sumOf { it.length + 2 } + n.length <= 56) shown += n else break
        val more = names.size - shown.size
        return if (more > 0) shown.joinToString(", ") + " and $more more" else if (shown.size == 1) shown[0] else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
    }

    /** The first few words of a name, without codes and shouting. */
    private fun short(name: String): String {
        val out = StringBuilder()
        name.lineSequence().first().split(' ', '|').filter { w -> w.any(Char::isLetterOrDigit) && !(w.length >= 6 && w.count(Char::isDigit) >= 3) }.take(6).forEach { w ->
            if (out.isNotEmpty() && out.length + w.length > 34) return@forEach
            if (out.isNotEmpty()) out.append(' ')
            out.append(if (w.length > 3 && w.none { it.isLowerCase() || it.isDigit() }) w.lowercase() else w)
        }
        return out.toString().trim(',', '-', ':', ';', '(', ' ').replaceFirstChar(Char::uppercase)
    }
}
