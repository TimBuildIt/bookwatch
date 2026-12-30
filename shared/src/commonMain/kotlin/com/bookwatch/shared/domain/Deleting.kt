package com.bookwatch.shared.domain

import com.bookwatch.shared.schema.AssetEvent
import com.bookwatch.shared.schema.Credit
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Entity
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.store.Store

/** Deletes any record the way its kind needs, one or several at once. The app and the web page both use it. */
class Deleting(private val store: Store, private val documents: Documents, private val books: Books, private val time: TimeBook) {

    /** Why [e] can't be deleted, or null. */
    fun problem(e: Entity): String? {
        if (e is Document) return documents.deleteProblem(e)
        val used = USES[e.table.name].orEmpty().any { (table, column) -> store.list(Tables.byName(table)!!, "\"$column\" = ?", listOf(e.id)).isNotEmpty() }
        if (used && e.table.name in listOf("rate", "tax_rate")) return "Something still uses this one. Pick another one there first."
        return if (used) "${(e.values["name"] as? String).orEmpty().ifBlank { "It" }} is used in the books, so it can't be deleted. Archive it instead; it then stops showing up in the pickers." else null
    }

    fun delete(e: Entity) {
        problem(e)?.let { throw BookException(it) }
        when (e) {
            is TimeEntry -> time.delete(e)
            is Document -> documents.delete(e)
            is Txn -> books.delete(e)
            is Credit -> documents.deleteCredit(e)
            is AssetEvent -> books.deleteEvent(e)
            else -> store.delete(e)
        }
    }

    /** Deletes what can be deleted and says what couldn't be, so one record in use doesn't keep the others. */
    fun all(list: List<Entity>): List<String> = list.mapNotNull { e -> try { delete(e); null } catch (x: BookException) { x.message } catch (x: IllegalStateException) { x.message } }

    private companion object {
        val USES = mapOf(
            "party" to listOf("document" to "party_id", "txn" to "party_id", "credit" to "party_id", "time_entry" to "party_id", "project" to "party_id", "asset" to "party_id", "asset_event" to "party_id", "item_vendor" to "party_id"),
            "money_account" to listOf("txn" to "account_id", "txn" to "to_account_id"),
            "category" to listOf("txn" to "category_id", "txn_split" to "category_id", "line" to "category_id", "party" to "category_id"),
            "item" to listOf("line" to "item_id", "txn_split" to "item_id"),
            "asset" to listOf("asset_event" to "asset_id", "txn" to "asset_id", "txn_split" to "asset_id", "document" to "asset_id", "line" to "asset_id"),
            "rate" to listOf("party" to "rate_id", "document" to "rate_id", "task" to "rate_id", "company" to "rate_id"),
            "tax_rate" to listOf("party" to "tax_rate_id", "document" to "tax_rate_id", "company" to "tax_rate_id"),
            "project" to listOf("document" to "project_id", "txn" to "project_id", "txn_split" to "project_id", "line" to "project_id", "time_entry" to "project_id"),
        )
    }
}
