package com.bookwatch.shared.access

import com.bookwatch.shared.schema.DocType

/** The parts of a company's books that permissions are given for. */
enum class Area(val key: String, val label: String, val hint: String) {
    Time("time", "Time", "“Own” is only their own hours, without rates"),
    Work("work", "Work orders", "Prices stay hidden without Sales"),
    Sales("sales", "Quotes and invoices", "Also shows rates and prices"),
    Money("money", "Money", "Accounts, income and expenses"),
    Purchasing("purchasing", "Purchasing", "“Own” can only hand in receipts"),
    Inventory("inventory", "Inventory", ""),
    Assets("assets", "Vehicles and assets", ""),
    Projects("projects", "Projects", ""),
    Contacts("contacts", "People: customers and suppliers", "Without it only names show"),
    Admin("admin", "Company and people", "Can change settings and permissions"),
}

enum class Level(val label: String) { None("None"), Own("Own"), View("View"), Edit("Edit") }

typealias Values = Map<String, Any?>

/**
 * What one person may see and change in one company. The app uses this to hide things; the server uses the very
 * same rules to leave rows and columns out and to refuse changes, so a modified app gains nothing.
 */
class Access(private val levels: Map<Area, Level>, val memberId: String?) {
    fun level(a: Area): Level = levels[a] ?: Level.None
    fun view(a: Area) = level(a) >= Level.View
    fun edit(a: Area) = level(a) >= Level.Edit
    /** At least their own rows. */
    fun own(a: Area) = level(a) >= Level.Own

    fun encode(): String = levels.entries.filter { it.value != Level.None }.sortedBy { it.key.ordinal }
        .joinToString(",") { "${it.key.key}=${it.value.name.lowercase()}" }

    /**
     * Whether this person gets [row] at all. [parent] finds the row a child row belongs to
     * (a line's document, a break's time entry, a picture's owner).
     */
    fun sees(table: String, row: Values, parent: (table: String, id: String) -> Values?): Boolean = when (table) {
        "company", "member", "party", "project" -> levels.any { it.value != Level.None }
        "rate" -> view(Area.Sales) || edit(Area.Admin)
        "tax_rate" -> view(Area.Sales) || view(Area.Purchasing) || edit(Area.Admin)
        "category" -> view(Area.Money) || view(Area.Purchasing)
        "money_account", "txn", "txn_split", "credit" -> view(Area.Money)
        "item" -> view(Area.Inventory) || view(Area.Work) || view(Area.Purchasing) || view(Area.Sales)
        "item_vendor" -> view(Area.Purchasing) || edit(Area.Inventory)
        "stock_move" -> view(Area.Inventory)
        "asset", "asset_event", "service_plan" -> view(Area.Assets)
        "document" -> view(areaOf(row)) || pickable(row)
        "line" -> parent("document", row.str("document_id"))?.let { view(areaOf(it)) } ?: false
        // Only names, for whoever puts time on them. They stay when the work order is finished, so one that is opened again has them.
        "task" -> view(Area.Work) || own(Area.Time)
        "time_entry" -> view(Area.Time) || own(Area.Time) && mine(row)
        "time_pause" -> view(Area.Time) || own(Area.Time) && parent("time_entry", row.str("entry_id"))?.let(::mine) == true
        "receipt" -> view(Area.Purchasing) || own(Area.Purchasing) && mine(row)
        "attachment" -> {
            val owner = row.str("owner_table")
            owner == "company" || owner in OWNERS && parent(owner, row.str("owner_id"))?.let { sees(owner, it, parent) && !(owner == "document" && !view(areaOf(it))) } == true
        }
        "conflict" -> view(Area.Admin)
        else -> false
    }

    /** Columns of [row] this person may not see. They are left out when sending and ignored when receiving. */
    fun hidden(table: String, row: Values): Set<String> = when (table) {
        "member" -> if (view(Area.Admin)) emptySet() else if (row["id"] == memberId) setOf("pay_cents") else setOf("pay_cents", "access", "user_id")
        "party" -> if (view(Area.Contacts)) emptySet() else PARTY_DETAILS
        "project" -> if (view(Area.Projects)) emptySet() else setOf("budget_cents", "notes")
        "document" -> when {
            !view(areaOf(row)) -> WORK_ORDER_DETAILS
            areaOf(row) == Area.Work && !view(Area.Sales) -> DOCUMENT_MONEY
            else -> emptySet()
        }
        // The person's own document type decides; a work order's prices also need Sales.
        "line" -> if (view(Area.Sales) || view(Area.Purchasing)) emptySet() else LINE_MONEY
        "time_entry" -> if (view(Area.Sales)) emptySet() else TIME_MONEY
        "task" -> (if (view(Area.Sales)) emptySet() else setOf("rate_id")) + (if (view(Area.Work)) emptySet() else setOf("notes"))
        "item" -> if (view(Area.Purchasing) || edit(Area.Inventory)) emptySet() else setOf("cost_price", "markup_percent")
        "asset" -> if (edit(Area.Assets) || view(Area.Money)) emptySet() else setOf("price_cents", "value_cents")
        else -> emptySet()
    }

    /** Null when the change is allowed, otherwise why not. [old] is null for a new row. */
    fun refusal(table: String, old: Values?, new: Values, parent: (table: String, id: String) -> Values?): String? {
        fun need(ok: Boolean, what: String) = if (ok) null else "You don't have permission to $what."
        return when (table) {
            "company", "member" -> need(edit(Area.Admin), "change company settings")
            "rate", "tax_rate" -> need(edit(Area.Sales) || edit(Area.Admin), "change rates")
            "category" -> need(edit(Area.Money), "change categories")
            "money_account", "txn", "txn_split", "credit" -> need(edit(Area.Money), "change accounts and transactions")
            "party" -> need(edit(Area.Contacts), "change customers and suppliers")
            "project" -> need(edit(Area.Projects), "change projects")
            "item", "stock_move" -> need(edit(Area.Inventory), "change inventory")
            "item_vendor" -> need(edit(Area.Inventory) || edit(Area.Purchasing), "change supplier prices")
            "asset", "asset_event", "service_plan" -> need(edit(Area.Assets), "change assets")
            "document" -> need(edit(areaOf(new)) && (old == null || edit(areaOf(old))), "change this document")
            "line", "task" -> {
                val docs = listOfNotNull(new, old).map { parent("document", it.str("document_id")) }
                need(docs.all { it != null && edit(areaOf(it)) }, "change this document")
            }
            "time_entry" -> when {
                edit(Area.Time) -> null
                !own(Area.Time) || !mine(new) || old != null && !mine(old) -> need(false, "change other people's time")
                old?.get("invoice_id") != null -> "This time has been invoiced and can't be changed."
                else -> null
            }
            "time_pause" -> {
                val entries = listOfNotNull(new, old).map { parent("time_entry", it.str("entry_id")) }
                when {
                    edit(Area.Time) -> null
                    !own(Area.Time) || entries.any { it == null || !mine(it) } -> need(false, "change other people's time")
                    entries.any { it?.get("invoice_id") != null } -> "This time has been invoiced and can't be changed."
                    else -> null
                }
            }
            "receipt" -> when {
                edit(Area.Purchasing) -> null
                own(Area.Purchasing) && mine(new) && (old == null || mine(old)) && new["status"] == "review" && new["txn_id"] == null -> null
                else -> need(false, "change receipts")
            }
            "attachment" -> {
                val owner = new.str("owner_table")
                val row = if (owner in OWNERS) parent(owner, new.str("owner_id")) else null
                // Re-pointing a file at another record needs permission on both.
                val before = old?.takeIf { it["owner_id"] != new["owner_id"] || it["owner_table"] != new["owner_table"] }
                val beforeRow = before?.let { if (it.str("owner_table") in OWNERS) parent(it.str("owner_table"), it.str("owner_id")) else null }
                when {
                    row == null -> "The record this file belongs to doesn't exist."
                    before != null && (beforeRow == null || refusal(before.str("owner_table"), beforeRow, beforeRow, parent) != null) -> need(false, "move this file")
                    else -> refusal(owner, row, row, parent)
                }
            }
            "conflict" -> need(edit(Area.Admin), "settle conflicts")
            else -> "Unknown table."
        }
    }

    private fun mine(row: Values) = memberId != null && row["member_id"] == memberId

    /** Someone who only records time still needs the names of the open work orders. */
    private fun pickable(row: Values) =
        row["type"] == DocType.WORK_ORDER && own(Area.Time) && row["status"] !in FINAL

    companion object {
        /** Statuses after which a document is finished; anything else keeps it on every phone. */
        val FINAL = listOf("paid", "closed", "invoiced", "received", "accepted", "declined", "cancelled")

        private val OWNERS = setOf("company", "document", "txn", "receipt", "asset", "asset_event", "item", "project", "time_entry", "party")
        private val PARTY_DETAILS = setOf("contact", "phone", "email", "website", "address", "account_number", "notes", "due_days", "tax_exempt", "tax_rate_id", "rate_id", "category_id")
        private val DOCUMENT_MONEY = setOf("rate_id", "tax_rate_id", "tax_percent", "discount_cents", "total_cents", "tax_cents", "terms")
        private val WORK_ORDER_DETAILS = DOCUMENT_MONEY + setOf("description", "notes", "site_address", "asset_id", "source_id", "their_number", "po_number", "meter", "meter_unit")
        private val LINE_MONEY = setOf("unit_price", "unit_cost", "markup_percent", "amount_cents", "taxable", "category_id", "source_txn_id")
        private val TIME_MONEY = setOf("rate_id", "rate_cents", "overtime_daily_minutes", "overtime_weekly_minutes", "overtime_percent", "mileage_price", "locked_cents", "invoice_id", "billable", "invoice_line_id")

        fun areaOf(document: Values): Area = when (document["type"]) {
            DocType.WORK_ORDER -> Area.Work
            DocType.QUOTE, DocType.INVOICE -> Area.Sales
            else -> Area.Purchasing
        }

        fun decode(text: String, memberId: String?): Access = Access(
            text.split(',').mapNotNull { part ->
                val (k, v) = part.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
                val area = Area.entries.firstOrNull { it.key == k.trim() } ?: return@mapNotNull null
                val level = Level.entries.firstOrNull { it.name.equals(v.trim(), ignoreCase = true) } ?: return@mapNotNull null
                area to level
            }.toMap(),
            memberId,
        )

        fun full(memberId: String?) = Access(Area.entries.associateWith { Level.Edit }, memberId)
    }
}

/** Starting points when inviting someone. */
enum class Role(val label: String, val access: String) {
    TimeOnly("Employee: own time only", "time=own"),
    Field("Field worker: time, work orders, receipts", "time=own,work=edit,purchasing=own,inventory=view"),
    Office("Office: everything except people", Area.entries.filter { it != Area.Admin }.joinToString(",") { "${it.key}=edit" }),
    Accountant("Accountant: look only", Area.entries.filter { it != Area.Admin }.joinToString(",") { "${it.key}=view" }),
    Owner("Owner: everything", Area.entries.joinToString(",") { "${it.key}=edit" }),
}

private fun Values.str(key: String): String = this[key] as? String ?: ""
