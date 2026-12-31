package com.bookwatch.server

import com.bookwatch.shared.access.Access
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.access.Role
import com.bookwatch.shared.domain.ClosedYears
import com.bookwatch.shared.domain.Ledger
import com.bookwatch.shared.domain.MILE
import com.bookwatch.shared.domain.People
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.TableDef
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.isUuid
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.sync.Carry
import com.bookwatch.shared.sync.History
import com.bookwatch.shared.sync.HistoryEntry
import com.bookwatch.shared.sync.HistoryRequest
import com.bookwatch.shared.sync.HistoryResponse
import com.bookwatch.shared.sync.PullRequest
import com.bookwatch.shared.sync.PullResponse
import com.bookwatch.shared.sync.PullRow
import com.bookwatch.shared.sync.PushRequest
import com.bookwatch.shared.sync.PushResponse
import com.bookwatch.shared.sync.PushResult
import com.bookwatch.shared.sync.PushRow
import com.bookwatch.shared.sync.RowsRequest
import com.bookwatch.shared.sync.RowsResponse
import com.bookwatch.shared.sync.SignInName
import com.bookwatch.shared.sync.fromJson
import com.bookwatch.shared.sync.toJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.sql.Connection
import java.time.LocalDate
import java.time.ZoneId

/** Looks rows up by id and remembers them, so checking a page of rows doesn't ask the database for each parent. */
class Lookup(private val c: Connection, private val company: String) {
    private val seen = HashMap<Pair<String, String>, Row?>()

    fun get(table: String, id: String): Row? = seen.getOrPut(table to id) { Books.read(c, company, table, listOf(id))[id] }
    fun put(table: String, id: String, row: Row) { seen[table to id] = row }

    fun load(table: String, ids: Collection<String>) {
        val missing = ids.filter { it.isNotEmpty() && (table to it) !in seen }.distinct()
        if (missing.isEmpty()) return
        val found = Books.read(c, company, table, missing)
        missing.forEach { seen[table to it] = found[it] }
    }

    /** Fetches everything needed to judge [rows] at once. */
    fun parentsOf(table: String, rows: Collection<Row>) {
        when (table) {
            "line", "task" -> load("document", rows.map { it["document_id"] as String })
            "time_pause" -> load("time_entry", rows.map { it["entry_id"] as String })
            "attachment" -> rows.groupBy { it["owner_table"] as String }.forEach { (t, list) -> if (Tables.byName(t) != null) load(t, list.map { it["owner_id"] as String }) }
        }
    }
}

/** The companies' data. Every statement here names the company; nothing reads or writes across companies. */
class Books(private val db: Db) {

    fun create(user: User, id: String, memberId: String, name: String) = db.tx { c ->
        if (!isUuid(id) || !isUuid(memberId)) throw Refused(400, "Not a valid id.")
        if (c.query("SELECT 1 FROM _books WHERE company_id = ?", id) { true }.isNotEmpty()) {
            // Asked again after a lost answer.
            if (c.query("SELECT 1 FROM member WHERE company_id = ? AND user_id = ? AND deleted_at IS NULL", id, user.id) { true }.isNotEmpty()) return@tx
            throw Refused(409, "This company is already on the server. Ask its owner for an invite.")
        }
        if (!user.admin) throw Refused(403, "Only the server's owner can add companies.")
        c.run("INSERT INTO _books (company_id, created_at) VALUES (?, ?)", id, Auth.now())
        write(c, id, "company", id, mapOf("name" to name.take(200)), memberId, user.device, session = user.session)
        write(c, id, "member", memberId, mapOf("name" to user.name, "user_id" to user.id, "access" to Role.Owner.access, "active" to 1L), memberId, user.device, session = user.session)
    }

    // ---- Receiving changes

    /** Applies each change or says why not. All of them are saved together, one company at a time. */
    fun push(c: Connection, signedIn: Seat, request: PushRequest): PushResponse {
        // Through another server all of a person's devices share one sign-in; the request says which one it was.
        // The web page's copy has no sign-in of its own and names the browser, which has to be this person's.
        val session = signedIn.session ?: request.session.takeIf { it.isNotEmpty() }?.let { id ->
            c.query("SELECT s.id FROM _session s JOIN member m ON m.user_id = s.user_id WHERE s.id = ? AND m.company_id = ? AND m.id = ?", id, signedIn.companyId, signedIn.memberId) { it.getString(1) }.firstOrNull()
        }
        val seat = Seat(signedIn.companyId, signedIn.memberId, signedIn.access, request.device.take(100).ifEmpty { signedIn.device }, session)

        lock(c, seat.companyId)
        if (restored(c, seat.companyId, request.since, request.mark)) return PushResponse(restored = true)
        val lookup = Lookup(c, seat.companyId)
        return PushResponse(request.rows.map { row ->
            val done = c.query("SELECT version FROM _mutation WHERE company_id = ? AND mutation = ?", seat.companyId, row.mutation) { it.getLong(1) }.firstOrNull()
            if (done != null) return@map PushResult(row.table, row.id, row.mutation, done)
            val result = try { apply(c, seat, lookup, row) } catch (e: IllegalArgumentException) { PushResult(row.table, row.id, row.mutation, refused = "Not readable: ${e.message}") }
            if (result.refused == null) c.run("INSERT INTO _mutation (company_id, mutation, version) VALUES (?, ?, ?)", seat.companyId, row.mutation, result.version)
            result
        })
    }

    private fun apply(c: Connection, seat: Seat, lookup: Lookup, row: PushRow): PushResult {
        fun refuse(why: String) = PushResult(row.table, row.id, row.mutation, refused = why)
        val t = Tables.byName(row.table) ?: return refuse("This server is too old to know “${row.table}”. Update it.")
        if (!isUuid(row.id) || !isUuid(row.mutation)) return refuse("Not a valid id.")
        val old = lookup.get(t.name, row.id)
        val sent = fromJson(t, row.values) - setOf("created_at", "updated_at")
        // A change to something the server has never seen can't be judged or completed.
        if (old == null && (t.columns.any { it.name !in sent && !it.nullable && it.default == "" && it.name in REQUIRED })) return refuse("The server doesn't have this record.")
        val hidden = seat.access.hidden(t.name, old ?: (defaults(t) + sent))
        val mine = sent - hidden
        val new = (old ?: defaults(t)) + mine + mapOf("id" to row.id, "company_id" to seat.companyId)
        val parent = { table: String, id: String -> lookup.get(table, id) }
        seat.access.refusal(t.name, old, new, parent)?.let { return refuse(it) }
        lookup.get("company", seat.companyId)?.let { own ->
            ClosedYears.problem(own["closed_years"] as String, own["name"] as String, t, old, new, parent)?.let { return refuse(it) }
        }
        if (t.name == "company" && row.id != seat.companyId) return refuse("That isn't this company.")
        if (t.name == "member" && old != null && removesLastAdmin(c, seat.companyId, row.id, new)) return refuse("Someone has to stay in charge of the company.")

        val at = minOf(row.at, Auth.now())
        val values = HashMap(mine)
        if (old == null) {
            values["created_at"] = (row.values["created_at"] as? JsonPrimitive)?.content?.toLongOrNull()?.coerceAtMost(Auth.now()) ?: at
            fillIn(seat, lookup, t, new, hidden).forEach { (k, v) -> values[k] = v }
        } else if (row.base < old["version"] as Long) {
            settle(c, seat, t, row, old, values, at)
        }
        val version = write(c, seat.companyId, t.name, row.id, values, seat.memberId, seat.device, at, old, seat.session)
        lookup.put(t.name, row.id, read(c, seat.companyId, t.name, listOf(row.id)).getValue(row.id))
        if (old == null || old["party_id"] != new["party_id"]) knowParty(c, seat, lookup, t.name, new)
        return PushResult(row.table, row.id, row.mutation, version)
    }

    /** A sale makes someone a customer and a purchase a supplier, also when an older app or someone without contacts sends it. */
    private fun knowParty(c: Connection, seat: Seat, lookup: Lookup, table: String, row: Row) {
        val role = People.role(table, row) { lookup.get("document", it) } ?: return
        val id = row["party_id"] as String
        val party = lookup.get("party", id)?.takeIf { it["deleted_at"] == null && it[role] != 1L } ?: return
        write(c, seat.companyId, "party", id, mapOf(role to 1L), seat.memberId, "server", known = party, session = seat.session)
        lookup.put("party", id, read(c, seat.companyId, "party", listOf(id)).getValue(id))
    }

    /**
     * The row changed on the server after this device last saw it. Different columns simply combine. For the same
     * column the later change wins, and the other one is kept in the conflict table for a person to look at.
     */
    private fun settle(c: Connection, seat: Seat, t: TableDef<*>, row: PushRow, old: Row, values: HashMap<String, Any?>, at: Long) {
        val theirs = HashMap<String, Long>()
        c.query("SELECT changes, at FROM _log WHERE company_id = ? AND tbl = ? AND id = ? AND version > ? AND device != ? ORDER BY version", seat.companyId, t.name, row.id, row.base, seat.device) { it.getString(1) to it.getLong(2) }
            .forEach { (changes, when_) -> Json.parseToJsonElement(changes).jsonObject.keys.forEach { theirs[it] = when_ } }
        values.keys.toList().forEach { column ->
            val changedAt = theirs[column] ?: return@forEach
            val server = old[column]
            val device = values[column]
            if (server == device) return@forEach
            val keepServer = changedAt > at
            if (keepServer) values.remove(column)
            if (column in WORKED_OUT) return@forEach
            write(
                c, seat.companyId, "conflict", newId(),
                mapOf(
                    "table_name" to t.name, "record_id" to row.id, "column_name" to column, "member_id" to seat.memberId,
                    "kept" to (if (keepServer) server else device)?.toString(), "lost" to (if (keepServer) device else server)?.toString(),
                ),
                seat.memberId, "server",
            )
        }
    }

    /** Rates and prices this person can't see are filled in here, so the owner doesn't find them empty. */
    private fun fillIn(seat: Seat, lookup: Lookup, t: TableDef<*>, new: Row, hidden: Set<String>): Row {
        if (t.name == "time_entry" && "rate_cents" in hidden) {
            val order = (new["work_order_id"] as String?)?.let { lookup.get("document", it) }
            val party = (order?.get("party_id") ?: new["party_id"]) as String?
            val company = lookup.get("company", seat.companyId)
            val task = (new["task_id"] as String?)?.let { lookup.get("task", it) }?.takeIf { it["document_id"] == new["work_order_id"] && it["deleted_at"] == null }
            val rate = (task?.get("rate_id") ?: order?.get("rate_id") ?: party?.let { lookup.get("party", it) }?.get("rate_id") ?: company?.get("rate_id")) as String?
            val r = rate?.let { lookup.get("rate", it) }
            // An older app, or one that hadn't heard of a switch yet, may count in the other unit.
            val usual = if (company?.get("units") == Units.Metric.key) Units.Metric else Units.Imperial
            val mileage = Units.price(company?.get("mileage_price") as Long? ?: 0L, usual.distance, new["mileage_unit"] as String? ?: MILE)
            return mapOf("billable" to 1L, "mileage_price" to mileage) + if (r == null) emptyMap() else mapOf(
                "rate_id" to rate, "rate_cents" to r["hourly_cents"], "overtime_daily_minutes" to r["overtime_daily_minutes"],
                "overtime_weekly_minutes" to r["overtime_weekly_minutes"], "overtime_percent" to r["overtime_percent"],
            )
        }
        if (t.name == "line" && "unit_price" in hidden) {
            val item = (new["item_id"] as String?)?.let { lookup.get("item", it) } ?: return emptyMap()
            val markup = item["markup_percent"] as Long
            val price = if (markup > 0) item["cost_price"] as Long else item["sell_price"] as Long
            return mapOf(
                "unit_price" to price, "unit_cost" to item["cost_price"], "markup_percent" to markup, "taxable" to item["taxable"],
                "amount_cents" to com.bookwatch.shared.money.lineAmount(new["qty"] as Long, price, markup),
            )
        }
        return emptyMap()
    }

    private fun removesLastAdmin(c: Connection, company: String, id: String, new: Row): Boolean {
        fun admin(r: Row) = r["deleted_at"] == null && r["active"] == 1L && r["user_id"] != null && Access.decode(r["access"] as String, null).edit(Area.Admin)
        if (admin(new)) return false
        val others = c.query("${select(Tables.member)} WHERE company_id = ? AND id != ?", company, id) { row(Tables.member, it) }
        return others.none(::admin)
    }

    /** Tells one change from any other that could ever have the same number. */
    private fun mark(c: Connection, company: String, version: Long): String =
        c.query("SELECT tbl, id, device, received_at FROM _log WHERE company_id = ? AND version = ?", company, version) { Auth.sha("${it.getString(1)}|${it.getString(2)}|${it.getString(3)}|${it.getLong(4)}").take(16) }.firstOrNull().orEmpty()

    /** Whether this database is older than what the device has already seen, which only happens after a backup was put back. */
    private fun restored(c: Connection, company: String, since: Long, mark: String) =
        since > c.query("SELECT seq FROM _books WHERE company_id = ?", company) { it.getLong(1) }.first() || mark.isNotEmpty() && mark != mark(c, company, since)

    // ---- Sending changes

    fun pull(c: Connection, seat: Seat, q: PullRequest): PullResponse {
        // One moment in time for the rows, the totals and the list of old rows.
        lock(c, seat.companyId)
        val company = seat.companyId
        if (restored(c, company, q.since, q.mark)) return PullResponse(emptyList(), 0, false, seat.access.encode(), seat.memberId, restored = true)
        val cut = q.from.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw Refused(400, "Not a date.") }
        val zone = runCatching { ZoneId.of(q.zone) }.getOrDefault(ZoneId.of("UTC"))
        val millis = cut?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: 0
        val projects = q.projects.filter(::isUuid)
        fun kept(table: String) = cut?.let { Ledger.kept(table, company, it.toString(), millis, projects) }

        val limit = q.limit.coerceIn(1, 5000)
        val page = c.query("SELECT tbl, id, version FROM _index WHERE company_id = ? AND version > ? ORDER BY version LIMIT ?", company, q.since, limit + 1) { Triple(it.getString(1), it.getString(2), it.getLong(3)) }
        val more = page.size > limit
        val shown = page.take(limit)
        val lookup = Lookup(c, company)
        val rows = shown.groupBy({ it.first }, { it.second }).flatMap { (table, ids) -> visible(c, seat, lookup, table, ids, kept(table)) }.sortedBy { it.version }
        val next = shown.lastOrNull()?.third ?: q.since
        if (more) return PullResponse(rows, next, true, seat.access.encode(), seat.memberId, mark = mark(c, company, next))

        var old: Map<String, List<String>>? = null
        var hash = ""
        val carry = ArrayList<Carry>()
        if (cut != null) {
            val all = Ledger.PRUNED.associateWith { table ->
                val ids = c.query("SELECT id FROM \"$table\" WHERE company_id = ? AND deleted_at IS NULL AND id IN (${Ledger.aged(table, company, cut.toString(), millis)}) AND ${kept(table)} ORDER BY id", company) { it.getString(1) }
                // Only what this person may see; otherwise the phone would keep asking for it.
                ids.chunked(1000).flatMap { part -> visible(c, seat, lookup, table, part, null) }.filter { it.values["deleted_at"].let { d -> d == null || d is JsonNull } }.map { it.id }
            }.filterValues { it.isNotEmpty() }
            hash = Auth.sha(all.entries.joinToString("|") { it.key + it.value.joinToString(",") } + q.from)
            if (hash != q.oldHash) old = all
            fun sums(kind: String, sql: String) = c.query("SELECT k, SUM(n) FROM ($sql) AS s GROUP BY k") { Carry(kind, it.getString(1), it.getLong(2)) }
            if (seat.access.view(Area.Money)) carry += sums("balance", Ledger.balances(company, "NOT ${kept("txn")}"))
            if (seat.access.view(Area.Inventory)) carry += sums(
                "stock",
                Ledger.stock(
                    company, "d.id IN (SELECT id FROM document WHERE company_id = '$company' AND NOT ${kept("document")})",
                    "t.id IN (SELECT id FROM txn WHERE company_id = '$company' AND NOT ${kept("txn")})", "NOT (${kept("stock_move")})",
                ),
            )
        }
        return PullResponse(rows, next, false, seat.access.encode(), seat.memberId, old, hash, carry, mark(c, company, next))
    }

    fun rows(c: Connection, seat: Seat, q: RowsRequest): RowsResponse {
        val lookup = Lookup(c, seat.companyId)
        return RowsResponse(q.ids.entries.flatMap { (table, ids) -> if (Tables.byName(table) == null) emptyList() else visible(c, seat, lookup, table, ids.take(1000), null) })
    }

    /** These rows as this person may see them: rows they may not see are left out, hidden columns removed. */
    private fun visible(c: Connection, seat: Seat, lookup: Lookup, table: String, ids: List<String>, kept: String?): List<PullRow> {
        val t = Tables.byName(table) ?: return emptyList()
        val rows = read(c, seat.companyId, table, ids, kept).values
        lookup.parentsOf(table, rows)
        return rows.mapNotNull { r ->
            val id = r["id"] as String
            val version = r["version"] as Long
            if (!seat.access.sees(table, r, lookup::get)) {
                // It may have been visible before (a work order that is finished now): tell the phone to drop it.
                return@mapNotNull if (table in COMES_AND_GOES && r["deleted_at"] == null) PullRow(table, id, version, JsonObject(mapOf("deleted_at" to JsonPrimitive(r["updated_at"] as Long)))) else null
            }
            PullRow(table, id, version, toJson(t, r - seat.access.hidden(table, r)))
        }
    }

    // ---- Who changed what

    /** The log, newest first, for whoever runs the company. Records and columns they may not see are left out here too. */
    fun history(c: Connection, seat: Seat, q: HistoryRequest): HistoryResponse {
        if (!seat.access.view(Area.Admin)) throw Refused(403, "Only someone in charge of the company can see who changed what.")
        class Entry(val version: Long, val table: String, val id: String, val member: String?, val device: String, val at: Long, val changes: JsonObject, val session: String)
        val limit = q.limit.coerceIn(1, 1000)
        val found = c.query(
            "SELECT version, tbl, id, member_id, device, at, changes, session FROM _log WHERE company_id = ? AND version < ? AND tbl != 'conflict' " + (if (q.session.isEmpty()) "" else "AND session = ? ") +
                "ORDER BY version DESC LIMIT ?",
            *listOfNotNull(seat.companyId, if (q.before > 0) q.before else Long.MAX_VALUE, q.session.ifEmpty { null }, limit + 1).toTypedArray(),
        ) { Entry(it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getLong(6), Json.parseToJsonElement(it.getString(7)).jsonObject, it.getString(8).orEmpty()) }
        val lookup = Lookup(c, seat.companyId)
        val page = found.take(limit)
        page.groupBy { it.table }.forEach { (table, list) -> lookup.load(table, list.map { it.id }); lookup.parentsOf(table, list.mapNotNull { lookup.get(table, it.id) }) }
        val entries = page.mapNotNull { e ->
            val t = Tables.byName(e.table) ?: return@mapNotNull null
            val row = lookup.get(e.table, e.id) ?: return@mapNotNull null
            if (!seat.access.sees(e.table, row, lookup::get)) return@mapNotNull null
            val hidden = seat.access.hidden(e.table, row) + "raw_text"
            val changes = JsonObject(e.changes - hidden)
            if (changes.isEmpty()) null else HistoryEntry(e.version, e.at, e.member, e.device.startsWith("desk-"), e.table, e.id, toJson(t, row - hidden), changes, e.session)
        }
        val wanted = HashMap<String, MutableSet<String>>()
        entries.forEach { e ->
            e.member?.let { wanted.getOrPut("member") { HashSet() } += it }
            (e.changes.entries + e.row.entries).forEach { (column, v) ->
                val table = History.REFERENCES[column] ?: return@forEach
                (if (v is JsonArray) v else listOf(v)).forEach { id -> (id as? JsonPrimitive)?.takeIf { it.isString }?.let { wanted.getOrPut(table) { HashSet() } += it.content } }
            }
        }
        wanted.forEach { (table, ids) -> lookup.load(table, ids) }
        val names = HashMap<String, String>()
        fun name(table: String, id: String): String? = lookup.get(table, id)?.let { r -> History.title(table, r) { other -> other?.let { o -> if (table == "txn") lookup.get("party", o)?.get("name") as String? else null } } }
        // Being named in a record doesn't open another one: names follow the same rules.
        wanted.forEach { (table, ids) -> ids.forEach { id -> if (lookup.get(table, id)?.let { seat.access.sees(table, it, lookup::get) } == true) name(table, id)?.takeIf { it.isNotBlank() }?.let { names[id] = it } } }
        val sessions = (entries.map { it.session } + q.session).filter { it.isNotEmpty() }.distinct().mapNotNull { id ->
            // Only of people in this company: the server may have others.
            c.query("SELECT s.device_name, s.created_at FROM _session s JOIN member m ON m.user_id = s.user_id AND m.company_id = ? WHERE s.id = ?", seat.companyId, id) { SignInName(it.getString(1), it.getLong(2)) }.firstOrNull()?.let { id to it }
        }.toMap()
        return HistoryResponse(entries, names, if (found.size > limit) page.last().version else 0, sessions)
    }

    // ---- Files

    /** The file's record, when this person may see it (or, for [write], change it). */
    fun attachment(c: Connection, seat: Seat, id: String, write: Boolean): Row {
        val lookup = Lookup(c, seat.companyId)
        val a = (if (isUuid(id)) lookup.get("attachment", id) else null) ?: throw Refused(404, "There is no such file.")
        if (!seat.access.sees("attachment", a, lookup::get)) throw Refused(404, "There is no such file.")
        if (write) seat.access.refusal("attachment", a, a, lookup::get)?.let { throw Refused(403, it) }
        return a
    }

    companion object {
        /** Without these a new row makes no sense, so a change that lacks them is about a row we don't have. */
        private val REQUIRED = setOf("name", "type", "document_id", "entry_id", "txn_id", "item_id", "asset_id", "owner_id", "table_name", "status", "date")
        private val WORKED_OUT = setOf("total_cents", "tax_cents", "amount_cents", "position", "locked_cents")
        private val COMES_AND_GOES = setOf("document", "time_entry", "receipt")

        private fun select(t: TableDef<*>) = "SELECT " + (TableDef.SYSTEM + t.columns).joinToString { "\"${it.name}\"" } + ", version FROM \"${t.name}\""

        private fun row(t: TableDef<*>, rs: java.sql.ResultSet): Row {
            val out = HashMap<String, Any?>()
            val columns = TableDef.SYSTEM + t.columns
            columns.forEachIndexed { i, c -> out[c.name] = if (c.type == ColType.Text) rs.getString(i + 1) else rs.getLong(i + 1).takeUnless { rs.wasNull() } }
            out["version"] = rs.getLong(columns.size + 1)
            return out
        }

        fun read(c: Connection, company: String, table: String, ids: List<String>, also: String? = null): Map<String, Row> {
            val t = Tables.byName(table) ?: return emptyMap()
            return c.query("${select(t)} WHERE company_id = ? AND id = ANY(?)" + if (also != null) " AND $also" else "", company, ids) { row(t, it) }.associateBy { it["id"] as String }
        }

        fun list(c: Connection, company: String, table: String, where: String, vararg args: Any?): List<Row> {
            val t = Tables.byName(table)!!
            return c.query("${select(t)} WHERE company_id = ? AND deleted_at IS NULL AND $where", company, *args) { row(t, it) }
        }

        private fun defaults(t: TableDef<*>): Row = t.columns.associate { it.name to it.default } + ("deleted_at" to null)

        fun lock(c: Connection, company: String) {
            c.query("SELECT seq FROM _books WHERE company_id = ? FOR UPDATE", company) { it.getLong(1) }.firstOrNull() ?: throw Refused(404, "There is no such company here.")
        }

        /** Saves the columns that really change, gives the row the next version and writes down who changed what. */
        fun write(c: Connection, company: String, table: String, id: String, values: Row, memberId: String?, device: String, at: Long = Auth.now(), known: Row? = null, session: String? = null): Long {
            val t = Tables.byName(table)!!
            val old = known ?: read(c, company, table, listOf(id))[id]
            val changed = if (old == null) defaults(t) + values else values.filter { (k, v) -> old[k] != v }
            if (old != null && changed.isEmpty()) return old["version"] as Long
            val version = c.query("UPDATE _books SET seq = seq + 1 WHERE company_id = ? RETURNING seq", company) { it.getLong(1) }.first()
            if (old == null) {
                val all = changed + mapOf("id" to id, "company_id" to company, "updated_at" to at, "created_at" to (values["created_at"] ?: at))
                c.run("INSERT INTO \"$table\" (" + all.keys.joinToString { "\"$it\"" } + ", version) VALUES (" + all.keys.joinToString { "?" } + ", ?)", *all.values.toTypedArray(), version)
            } else {
                c.run("UPDATE \"$table\" SET " + changed.keys.joinToString { "\"$it\" = ?" } + ", updated_at = ?, version = ? WHERE company_id = ? AND id = ?", *changed.values.toTypedArray(), at, version, company, id)
            }
            c.run("INSERT INTO _index (company_id, tbl, id, version) VALUES (?, ?, ?, ?) ON CONFLICT (company_id, tbl, id) DO UPDATE SET version = EXCLUDED.version", company, table, id, version)
            val log = JsonObject(changed.filter { (k, v) -> old != null || v != t.column(k)?.default }.mapValues { (k, v) -> if (old == null) JsonArray(listOf(json(v))) else JsonArray(listOf(json(old[k]), json(v))) })
            c.run("INSERT INTO _log (company_id, version, tbl, id, member_id, device, at, received_at, changes, session) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)", company, version, table, id, memberId, device, at, Auth.now(), log.toString(), session)
            return version
        }

        private fun json(v: Any?): JsonElement = when (v) { null -> JsonNull; is Long -> JsonPrimitive(v); else -> JsonPrimitive(v.toString().take(2000)) }
    }
}
