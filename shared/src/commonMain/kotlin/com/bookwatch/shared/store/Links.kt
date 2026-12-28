package com.bookwatch.shared.store

import com.bookwatch.shared.access.Access
import com.bookwatch.shared.schema.ColType.Number
import com.bookwatch.shared.schema.ColType.Text
import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.Tables

/** How this device keeps one company. No [connectionId] means it only lives here. */
data class Link(
    val companyId: String,
    val connectionId: String?,
    val memberId: String?,
    val access: String,
    val cursor: Long,
    val keepFrom: String,
    val lastSync: Long,
    val problem: String,
    /** My own company that also keeps the time I work for this one. */
    val mirrorTo: String?,
) {
    fun accessRules(): Access = if (connectionId == null) Access.full(memberId) else Access.decode(access, memberId)
}

data class Connection(val id: String, val url: String, val userId: String, val username: String)

private const val LINK = "SELECT company_id, connection_id, member_id, access, cursor, keep_from, last_sync, problem, mirror_to FROM _link"

private fun Store.readLinks(where: String, args: List<Any?>) =
    rows("$LINK $where", args, listOf(Text, Text, Text, Text, Number, Text, Number, Text, Text)).map {
        Link(it[0] as String, it[1] as String?, it[2] as String?, it[3] as String, it[4] as Long, it[5] as String, it[6] as Long, it[7] as String, it[8] as String?)
    }

fun Store.links(): List<Link> = readLinks("ORDER BY rowid", emptyList())
fun Store.link(company: String): Link? = readLinks("WHERE company_id = ?", listOf(company)).firstOrNull()

fun Store.saveLink(l: Link) = tx {
    exec("DELETE FROM _link WHERE company_id = ?", listOf(l.companyId))
    exec(
        "INSERT INTO _link (company_id, connection_id, member_id, access, cursor, keep_from, last_sync, problem, mirror_to) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        listOf(l.companyId, l.connectionId, l.memberId, l.access, l.cursor, l.keepFrom, l.lastSync, l.problem, l.mirrorTo),
    )
    poke()
}

fun Store.connections(): List<Connection> =
    rows("SELECT id, url, user_id, username FROM _connection ORDER BY rowid", emptyList(), listOf(Text, Text, Text, Text))
        .map { Connection(it[0] as String, it[1] as String, it[2] as String, it[3] as String) }

fun Store.saveConnection(c: Connection) {
    exec("INSERT OR REPLACE INTO _connection (id, url, user_id, username) VALUES (?, ?, ?, ?)", listOf(c.id, c.url, c.userId, c.username))
    poke()
}

fun Store.deleteConnection(id: String) {
    exec("DELETE FROM _connection WHERE id = ?", listOf(id))
    poke()
}

/** Starts a set of books on this device, with its owner and the usual categories and accounts. */
fun Store.createLocalCompany(name: String, ownerName: String, personal: Boolean): Company = tx {
    val company = Tables.company.new("").apply { companyId = id; this.name = name; this.personal = personal }
    val owner = Tables.member.new(company.id) { this.name = ownerName; access = com.bookwatch.shared.access.Role.Owner.access }
    val checking = Tables.moneyAccount.new(company.id) { this.name = "Checking" }
    company.moneyAccountId = checking.id
    save(company, owner, checking, Tables.moneyAccount.new(company.id) { this.name = "Cash"; kind = "cash" })
    // Expense names follow the lines of the US Schedule C, so a year's total can be copied onto the tax form.
    val spending = if (personal) listOf("Groceries" to "", "Housing" to "", "Utilities" to "", "Vehicle and fuel" to "", "Insurance" to "", "Medical" to "Schedule A", "Clothing" to "", "Fun and travel" to "", "Property tax" to "Schedule A", "Other" to "")
    else listOf(
        "Materials and supplies" to "Line 22", "Vehicle and fuel" to "Line 9", "Tools and equipment" to "Line 13", "Repairs and maintenance" to "Line 21",
        "Contract labor" to "Line 11", "Wages" to "Line 26", "Insurance" to "Line 15", "Taxes and licenses" to "Line 23", "Rent" to "Line 20",
        "Utilities" to "Line 25", "Office" to "Line 18", "Advertising" to "Line 8", "Meals" to "Line 24b", "Other" to "Line 27",
    )
    spending.forEach { (n, line) -> save(Tables.category.new(company.id) { this.name = n; taxLine = line }) }
    (if (personal) listOf("Paycheck", "Interest", "Other income") else listOf("Sales", "Interest", "Other income"))
        .forEach { n -> save(Tables.category.new(company.id) { this.name = n; income = true }) }
    saveLink(Link(company.id, null, owner.id, "", 0, "", 0, "", null))
    company
}
