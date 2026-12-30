package com.bookwatch.shared.domain

import com.bookwatch.shared.access.Values
import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.TableDef
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Years that are finished and mustn't change any more: invoices, purchase invoices, goods receipts, money, time, stock
 * and what vehicles cost. Quotes, work orders and purchase orders don't count for a year and stay editable. The device
 * and the server both ask [problem] before saving anything.
 */
object ClosedYears {
    fun parse(text: String): Set<Int> = text.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()

    /** What may still happen to old records, because it belongs to a later year: being invoiced, being paid, being checked against the bank. */
    private val LATER = mapOf("time_entry" to setOf("invoice_id", "invoice_line_id", "locked_cents"), "txn" to setOf("cleared"), "document" to setOf("status"))

    /** Why this change isn't allowed, or null. [old] is null for a new row. */
    fun problem(closed: String, company: String, t: TableDef<*>, old: Values?, new: Values, parent: (table: String, id: String) -> Values?): String? {
        val years = parse(closed)
        if (years.isEmpty()) return null
        if (old == null) {
            // Made and deleted again before it was ever sent; or a picture added to something old, which changes no numbers.
            if (new["deleted_at"] != null || t.name == "attachment") return null
        } else {
            val changed = (t.columns.map { it.name } + "deleted_at").filter { old[it] != new[it] }.toSet()
            if (changed.isEmpty()) return null
            if (t.name == "attachment" && changed.none { it == "deleted_at" || it.startsWith("owner_") }) return null
            val unsettled = setOf("draft", "cancelled")
            if (LATER[t.name]?.containsAll(changed) == true && !(t.name == "document" && (old["status"] in unsettled || new["status"] in unsettled))) return null
        }
        val year = listOfNotNull(old, new).firstNotNullOfOrNull { row -> yearOf(t.name, row, parent)?.takeIf { it in years } } ?: return null
        return "$year is closed" + (if (company.isBlank()) "" else " for $company") + ". Someone in charge can unlock it in the company's settings."
    }

    private fun yearOf(table: String, row: Values, parent: (String, String) -> Values?): Int? {
        fun date(v: Any?) = (v as? String)?.take(4)?.toIntOrNull()
        fun of(t: String, id: Any?) = (id as? String)?.let { parent(t, it) }?.let { yearOf(t, it, parent) }
        return when (table) {
            "document" -> if (row["type"] in listOf(DocType.INVOICE, DocType.BILL, DocType.GOODS_RECEIPT)) date(row["date"]) else null
            "line" -> of("document", row["document_id"])
            "txn", "credit", "stock_move", "asset_event" -> date(row["date"])
            "txn_split" -> of("txn", row["txn_id"])
            "time_pause" -> of("time_entry", row["entry_id"])
            "receipt" -> of("txn", row["txn_id"])
            "attachment" -> (row["owner_table"] as? String)?.let { of(it, row["owner_id"]) }
            // The server doesn't know where the work was done. Around midnight on New Year's Eve it only counts as the old
            // year once that is so everywhere, so nobody's hours get refused by mistake.
            "time_entry" -> (row["start_at"] as? Long)?.let { at -> yearAt(at - 12 * HOUR).takeIf { it == yearAt(at + 14 * HOUR) } }
            else -> null
        }
    }

    private const val HOUR = 3_600_000L
    private fun yearAt(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).year
}

/** The years that can be closed or unlocked, newest first: finished ones with something in them, and those already closed. */
fun Store.yearsToClose(company: String, today: String, zone: TimeZone = TimeZone.currentSystemDefault()): List<Int> {
    val closed = ClosedYears.parse(get(Tables.company, company)?.closedYears.orEmpty())
    fun dates(table: String, where: String = "1=1") = rows("SELECT DISTINCT substr(date, 1, 4) FROM \"$table\" WHERE company_id = ? AND deleted_at IS NULL AND date IS NOT NULL AND $where", listOf(company), listOf(ColType.Text)).mapNotNull { (it[0] as? String)?.toIntOrNull() }
    val worked = of(Tables.timeEntry, listOf(company)).map { Instant.fromEpochMilliseconds(it.startAt).toLocalDateTime(zone).year }
    val used = dates("document", "type IN ('${DocType.INVOICE}', '${DocType.BILL}', '${DocType.GOODS_RECEIPT}')") + dates("txn") + dates("stock_move") + dates("asset_event") + worked
    return (used.filter { it < today.take(4).toInt() } + closed).distinct().sortedDescending()
}

/** Closes a finished year or opens it again. Everything has to be sent first, or the server would refuse what was still waiting. */
fun Store.closeYear(company: String, year: Int, close: Boolean, today: String) = tx {
    if (close && year >= today.take(4).toInt()) throw BookException("$year isn't over yet.")
    if (close && link(company)?.connectionId != null && dirtyCount(company) > 0) {
        throw BookException("Some changes haven't reached the server yet. Connect to it first, then close $year.")
    }
    val c: Company = get(Tables.company, company) ?: throw BookException("This company isn't here any more.")
    val years = ClosedYears.parse(c.closedYears)
    c.closedYears = (if (close) years + year else years - year).sorted().joinToString(",")
    save(c)
}
