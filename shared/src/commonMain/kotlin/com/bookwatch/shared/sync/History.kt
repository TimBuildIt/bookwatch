package com.bookwatch.shared.sync

import com.bookwatch.shared.access.Values
import com.bookwatch.shared.domain.DocKind
import com.bookwatch.shared.money.formatDecimal
import com.bookwatch.shared.money.formatMoney
import com.bookwatch.shared.money.formatPercent
import com.bookwatch.shared.money.formatPrice
import com.bookwatch.shared.money.formatQty
import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.Tables
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Asks for changes older than [before] (0: the latest), newest first, all of them or those made in one sign-in. */
@Serializable data class HistoryRequest(val before: Long = 0, val limit: Int = 500, val session: String = "")

/** [changes] has a column's old and new value, or only the new one when the record was just made. [names] are the ids in it that have a name. */
@Serializable data class HistoryEntry(val version: Long, val at: Long, val member: String?, val web: Boolean, val table: String, val id: String, val row: JsonObject, val changes: JsonObject, val session: String = "")
/** The device someone signed in on, and when. */
@Serializable data class SignInName(val device: String, val since: Long)
/** [next] is what to ask for as "before" to get older ones, 0 when there are none. */
@Serializable data class HistoryResponse(val entries: List<HistoryEntry>, val names: Map<String, String> = emptyMap(), val next: Long = 0, val sessions: Map<String, SignInName> = emptyMap())

/** One change in words. [session] and [device] are empty for changes from before sign-ins were written down. */
class Happening(val version: Long, val at: Long, val who: String, val web: Boolean, val table: String, val kind: String, val title: String, val action: String, val lines: List<String>, val session: String = "", val device: String = "", val since: Long = 0)

/** Turns the server's log into something a person can read; the app and the web page show the same. */
object History {
    /** Which table the id in a column belongs to. */
    val REFERENCES = mapOf(
        "party_id" to "party", "project_id" to "project", "item_id" to "item", "account_id" to "money_account", "to_account_id" to "money_account", "money_account_id" to "money_account",
        "category_id" to "category", "tax_rate_id" to "tax_rate", "rate_id" to "rate", "work_order_id" to "document", "document_id" to "document", "invoice_id" to "document", "source_id" to "document", "from_document_id" to "document", "to_document_id" to "document",
        "member_id" to "member", "assigned_to" to "member", "asset_id" to "asset", "plan_id" to "service_plan", "task_id" to "task", "txn_id" to "txn", "source_txn_id" to "txn", "logo_id" to "attachment",
    )

    /** Bookkeeping of the program itself, which says nothing to a person. */
    val INTERNAL = setOf("position", "import_key", "sha256", "file_hash", "invoice_line_id", "source_line_id", "mirror_of", "mirror_company", "user_id", "entry_id", "owner_id", "owner_table", "mime", "size", "raw_text", "created_at", "updated_at")

    private val KINDS = mapOf(
        "company" to "Company", "party" to "Customer or supplier", "rate" to "Hourly rate", "tax_rate" to "Sales tax", "project" to "Project", "task" to "Group", "line" to "Line", "time_entry" to "Time", "time_pause" to "Break",
        "money_account" to "Account", "category" to "Category", "txn" to "Money", "credit" to "Credit used", "txn_split" to "Split", "item" to "Item", "item_vendor" to "Supplier's price", "stock_move" to "Stock change", "asset" to "Vehicle or asset",
        "asset_event" to "Vehicle log", "service_plan" to "Service plan", "attachment" to "File", "receipt" to "Receipt", "member" to "Person",
    )
    private val LABELS = mapOf(
        "party_id" to "Customer or supplier", "task_id" to "Group", "start_at" to "Start", "end_at" to "End", "qty" to "Quantity", "amount_cents" to "Amount", "memo" to "Memo", "pay_cents" to "Pay an hour", "hourly_cents" to "Per hour",
        "access" to "Permissions", "active" to "Has access", "tax_materials" to "Taxes materials", "tax_labor" to "Taxes labor", "tax_purchases" to "Taxes purchases charged on", "tax_mileage" to "Taxes mileage",
        "asset_id" to "Vehicle or asset", "po_number" to "PO number", "their_number" to "Their number", "meter" to "Meter", "meter_unit" to "Meter in", "direction" to "In or out",
        "from_document_id" to "Credit from", "to_document_id" to "Used on", "txn_id" to "Money", "source_txn_id" to "Purchase", "source_id" to "Made from", "taxable" to "Taxed", "locked_cents" to "Invoiced amount", "due_on" to "Due", "tenths" to "Distance", "mileage_tenths" to "Distance", "mileage_unit" to "Distance in", "mileage_price" to "Price per mile or kilometer",
    )

    /** What a record is called, from the record itself. */
    fun title(table: String, row: Values, name: (String?) -> String?): String {
        fun s(k: String) = (row[k] as? String).orEmpty()
        return when (table) {
            "document" -> "${s("number")} ${s("title")}".trim()
            "task" -> listOfNotNull(name(s("document_id")), s("name")).filter { it.isNotBlank() }.joinToString(": ")
            "line" -> listOfNotNull(name(s("document_id")), s("description").lines().first()).filter { it.isNotBlank() }.joinToString(": ")
            "time_entry" -> name(s("member_id")).orEmpty()
            "txn" -> listOfNotNull(name(s("party_id")), s("memo")).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { s("type").replaceFirstChar(Char::uppercase) }
            "receipt" -> s("vendor_name")
            "credit" -> listOfNotNull(name(s("from_document_id")), name(s("to_document_id"))).joinToString(" → ")
            "item_vendor" -> listOfNotNull(name(s("item_id")), name(s("party_id"))).joinToString(", ")
            "stock_move" -> name(s("item_id")).orEmpty()
            "asset_event" -> listOfNotNull(name(s("asset_id")), s("description").ifBlank { s("kind") }).joinToString(": ")
            "txn_split" -> s("description")
            else -> s("name")
        }
    }

    /** What a table and a column are called for a person. */
    fun kind(table: String) = KINDS[table] ?: table.replace('_', ' ').replaceFirstChar(Char::uppercase)
    fun label(c: String) = LABELS[c] ?: c.removeSuffix("_cents").removeSuffix("_id").removeSuffix("_on").replace('_', ' ').replaceFirstChar(Char::uppercase)

    fun tell(answer: HistoryResponse, currency: String, zone: TimeZone): List<Happening> = answer.entries.mapNotNull { e ->
        val t = Tables.byName(e.table) ?: return@mapNotNull null
        val row = fromJson(t, e.row)
        val deleted = e.changes["deleted_at"] as? JsonArray
        val fresh = e.changes.values.none { it is JsonArray && it.size > 1 }
        fun local(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone)
        fun shown(column: String, v: Any?): String {
            val text = (v as? JsonPrimitive)?.contentOrNull
            if (v == null || v is JsonNull || text.isNullOrEmpty()) return "nothing"
            val n = v.longOrNull?.takeIf { t.column(column)?.type == ColType.Number } ?: return when {
                column in REFERENCES -> answer.names[text] ?: "something deleted"
                column == "status" && e.table == "document" -> (row["type"] as? String)?.let { DocKind.of(it).statusLabel(text) } ?: text
                column == "access" -> text.replace(',', ' ').replace('=', ':')
                column in setOf("status", "type", "kind") -> text.replace('_', ' ')
                else -> "“" + text.replace('\n', ' ').let { if (it.length > 120) it.take(120) + "…" else it } + "”"
            }
            return when {
                t.column(column)?.flag == true -> if (n != 0L) "yes" else "no"
                column.endsWith("_cents") -> formatMoney(n, currency)
                column.endsWith("_price") || column == "price" || column == "unit_cost" -> formatPrice(n, currency)
                column == "overtime_percent" -> "$n%"
                column == "percent" || column.endsWith("_percent") -> formatPercent(n)
                column == "meter" || column.endsWith("_meter") -> formatDecimal(n, 1)
                column == "qty" || column.endsWith("_qty") -> formatQty(n)
                column.endsWith("_tenths") -> formatDecimal(n, 1)
                column.endsWith("_at") -> local(n).let { "${it.date} ${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}" }
                else -> "$n"
            }
        }
        val lines = e.changes.entries.filter { it.key !in INTERNAL && it.key != "deleted_at" && t.column(it.key) != null }.mapNotNull { (c, v) ->
            val pair = v as? JsonArray ?: return@mapNotNull null
            if (e.table == "receipt" && c == "lines") return@mapNotNull "What was bought was changed".takeIf { pair.size > 1 }
            if (pair.size > 1) "${label(c)}: ${shown(c, pair[0])} → ${shown(c, pair[1])}" else if (pair.isEmpty() || pair[0] is JsonNull) null else "${label(c)}: ${shown(c, pair[0])}"
        }
        val action = when {
            deleted != null && deleted.last() !is JsonNull -> "deleted"
            deleted != null && deleted.size > 1 -> "brought back"
            fresh -> "added"
            else -> "changed"
        }
        // Only the program's own columns moved.
        if (action == "changed" && lines.isEmpty()) return@mapNotNull null
        val kind = if (e.table == "document") (row["type"] as? String)?.let { DocKind.of(it).label } ?: "Document" else KINDS[e.table] ?: e.table
        val title = title(e.table, row) { id -> answer.names[id] } + if (e.table == "time_entry") ", ${local(row["start_at"] as? Long ?: 0).date}" else ""
        Happening(e.version, e.at, e.member?.let { answer.names[it] ?: "?" } ?: "The server", e.web, e.table, kind, title, action, lines, e.session, answer.sessions[e.session]?.device.orEmpty(), answer.sessions[e.session]?.since ?: 0)
    }
}
