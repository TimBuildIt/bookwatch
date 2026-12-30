package com.bookwatch.shared.domain

import com.bookwatch.shared.access.Access
import com.bookwatch.shared.schema.isUuid

/**
 * SQL that adds up balances and stock, written so SQLite and PostgreSQL both run it. Neither is ever stored: a
 * balance is what the transactions say. The server runs the same sums over the rows a phone doesn't keep and
 * sends the result (the "carry"), so the phone's totals stay right.
 */
object Ledger {
    private fun q(id: String): String { require(isUuid(id)) { "Not an id: $id" }; return "'$id'" }
    private fun day(d: String): String { require(Regex("""\d{4}-\d{2}-\d{2}""").matches(d)) { "Not a date: $d" }; return "'$d'" }

    /** (account id, cents) rows, to be summed per account. [only] limits which transactions count. */
    fun balances(company: String, only: String = "1=1"): String {
        val from = "FROM txn t WHERE t.company_id = ${q(company)} AND t.deleted_at IS NULL AND ($only)"
        return "SELECT account_id AS k, CASE WHEN type = 'income' THEN amount_cents ELSE -amount_cents END AS n $from AND account_id IS NOT NULL " +
            "UNION ALL SELECT to_account_id AS k, amount_cents AS n $from AND type = 'transfer' AND to_account_id IS NOT NULL"
    }

    /**
     * (item id, quantity) rows. In: goods receipts, purchases entered without one, items on a receipt, count corrections.
     * Out: work orders, and invoice lines that didn't come from a work order.
     */
    fun stock(company: String, docs: String = "1=1", txns: String = "1=1", moves: String = "1=1"): String {
        val c = q(company)
        return "SELECT l.item_id AS k, CASE WHEN d.type IN ('goods_receipt', 'bill') THEN l.qty ELSE -l.qty END AS n FROM line l JOIN document d ON d.id = l.document_id AND d.company_id = l.company_id " +
            "WHERE l.company_id = $c AND l.deleted_at IS NULL AND d.deleted_at IS NULL AND l.item_id IS NOT NULL AND d.status != 'cancelled' " +
            "AND (d.type IN ('goods_receipt', 'work_order') OR (d.type IN ('bill', 'invoice') AND l.source_line_id IS NULL)) AND ($docs) " +
            "UNION ALL SELECT s.item_id AS k, s.qty AS n FROM txn_split s JOIN txn t ON t.id = s.txn_id AND t.company_id = s.company_id " +
            "WHERE s.company_id = $c AND s.deleted_at IS NULL AND t.deleted_at IS NULL AND s.item_id IS NOT NULL AND ($txns) " +
            "UNION ALL SELECT m.item_id AS k, m.qty AS n FROM stock_move m WHERE m.company_id = $c AND m.deleted_at IS NULL AND ($moves)"
    }

    private val finals = Access.FINAL.joinToString { "'$it'" }

    /**
     * Which rows of [table] a phone keeps when it keeps things from [from] on: anything newer, anything still
     * active, and everything belonging to [projects] or to an open document. Null means the table is always kept whole.
     */
    fun kept(table: String, company: String, from: String, fromMillis: Long, projects: List<String>): String? {
        val f = day(from)
        val c = q(company)
        val inProjects = if (projects.isEmpty()) "1=0" else "project_id IN (${projects.joinToString { q(it) }})"
        // An old invoice paid lately is needed to tell how much of the payment is sales tax.
        val paidLately = "id IN (SELECT document_id FROM txn WHERE company_id = $c AND deleted_at IS NULL AND document_id IS NOT NULL AND date >= $f)"
        // A customer's credit stays usable however old the invoice is that it came from.
        val moved = "(SELECT COALESCE(SUM(CASE WHEN (t.type = 'income') = (d.type = 'invoice') THEN t.amount_cents ELSE -t.amount_cents END), 0) FROM txn t WHERE t.document_id = d.id AND t.deleted_at IS NULL)" +
            " + (SELECT COALESCE(SUM(CASE WHEN x.to_document_id = d.id THEN x.amount_cents ELSE -x.amount_cents END), 0) FROM credit x WHERE (x.to_document_id = d.id OR x.from_document_id = d.id) AND x.deleted_at IS NULL)"
        val withCredit = "SELECT d.id FROM document d WHERE d.company_id = $c AND d.deleted_at IS NULL AND d.type IN ('invoice', 'bill') AND d.status IN ('paid', 'cancelled') AND $moved > CASE WHEN d.status = 'cancelled' THEN 0 ELSE d.total_cents END"
        val doc = "(date IS NULL OR date >= $f OR status NOT IN ($finals) OR $paidLately OR $inProjects OR id IN ($withCredit))"
        val openDocs = "SELECT id FROM document WHERE company_id = $c AND deleted_at IS NULL AND status NOT IN ($finals)"
        val txn = "(date >= $f OR document_id IN ($openDocs) OR document_id IN ($withCredit) OR work_order_id IN ($openDocs) OR $inProjects)"
        val time = "(start_at >= $fromMillis OR end_at IS NULL OR work_order_id IN ($openDocs) OR invoice_id IN ($openDocs) OR $inProjects)"
        fun child(column: String, parent: String, rule: String) = "$column IN (SELECT id FROM $parent WHERE company_id = $c AND ${yes(rule)})"
        return when (table) {
            "document" -> yes(doc)
            "line" -> yes(child("document_id", "document", doc))
            "txn" -> yes(txn)
            "txn_split" -> yes(child("txn_id", "txn", txn))
            "time_entry" -> yes(time)
            "time_pause" -> yes(child("entry_id", "time_entry", time))
            "stock_move" -> "date >= $f"
            "receipt" -> "(status = 'review' OR created_at >= $fromMillis)"
            else -> null
        }
    }


    /** Ids of [table]'s rows from before the cut-off, active or not. The phone and the server must agree on this. */
    fun aged(table: String, company: String, from: String, fromMillis: Long): String {
        val f = day(from)
        val c = q(company)
        return when (table) {
            "document", "txn", "stock_move" -> "SELECT id FROM $table WHERE company_id = $c AND date < $f"
            "line" -> "SELECT id FROM line WHERE company_id = $c AND document_id IN (SELECT id FROM document WHERE company_id = $c AND date < $f)"
            "txn_split" -> "SELECT id FROM txn_split WHERE company_id = $c AND txn_id IN (SELECT id FROM txn WHERE company_id = $c AND date < $f)"
            "time_entry" -> "SELECT id FROM time_entry WHERE company_id = $c AND start_at < $fromMillis"
            "time_pause" -> "SELECT id FROM time_pause WHERE company_id = $c AND entry_id IN (SELECT id FROM time_entry WHERE company_id = $c AND start_at < $fromMillis)"
            "receipt" -> "SELECT id FROM receipt WHERE company_id = $c AND created_at < $fromMillis"
            else -> error("$table is kept whole")
        }
    }
    // A comparison with an empty column is neither true nor false in SQL; this makes it plainly false.
    private fun yes(rule: String) = "(CASE WHEN $rule THEN 1 ELSE 0 END) = 1"

    val PRUNED = listOf("document", "line", "txn", "txn_split", "time_entry", "time_pause", "stock_move", "receipt")
}
