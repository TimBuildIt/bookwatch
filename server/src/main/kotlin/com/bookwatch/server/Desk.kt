package com.bookwatch.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.shared.domain.Accounting
import com.bookwatch.shared.domain.Billing
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.Deleting
import com.bookwatch.shared.domain.DocKind
import com.bookwatch.shared.domain.People
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.InvoiceDraft
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.domain.Reminders
import com.bookwatch.shared.domain.Reports
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.domain.closeYear
import com.bookwatch.shared.domain.yearsToClose
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.schema.AssetEvent
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Entity
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.Receipt
import com.bookwatch.shared.schema.TableDef
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.TimeEntry
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.schema.TxnSplit
import com.bookwatch.shared.schema.isUuid
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.store.saveConnection
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.FileVault
import com.bookwatch.shared.sync.History
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.KeepRules
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.fromJson
import com.bookwatch.shared.sync.saveKeepRules
import com.bookwatch.shared.sync.toJson
import com.bookwatch.shared.time.Periods
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import com.bookwatch.shared.domain.Books as Ledgers

/** The web pages of everyone signed in. */
class Desks(private val auth: Auth, private val db: Db, private val folder: File) {
    private val http = HttpClient(CIO)
    private val open = ConcurrentHashMap<String, Desk>()
    @Volatile var port = 8080

    fun of(user: User): Desk = open.computeIfAbsent(user.id) { Desk(user, auth, db, http, "http://127.0.0.1:$port", File(folder.apply { mkdirs() }, "${user.id}.db")) }
}

/**
 * One person's web pages. Behind them is the same thing the phone has: a local database kept up to date by the same
 * sync, and the same shared rules for invoices, time and money. So the web and the phone can't disagree, permissions are
 * checked in one place, and companies on other servers keep working here while those servers are away. The database is a
 * copy and may be deleted.
 */
class Desk(private val user: User, private val auth: Auth, private val db: Db, http: HttpClient, private val url: String, file: File) {
    private val log = LoggerFactory.getLogger("bookwatch.desk")
    private val store = Store(JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}"))
    private var zone: TimeZone = TimeZone.currentSystemDefault()
    private val today = { com.bookwatch.shared.domain.todayIso(zone) }
    private val documents = Documents(store, today)
    private val time = TimeBook(store)
    private val billing = Billing(store, documents, time)
    private val books = Ledgers(store, documents, today)
    private val reports = Reports(store, time)
    private val deleting = Deleting(store, documents, books, time)
    private val reminders = Reminders(store, books, documents, today)
    private val periods get() = Periods(zone)
    private val token by lazy { auth.deskToken(user.id) }

    // Files go straight between the browser and the server; this copy never holds any.
    private val noFiles = object : FileVault {
        override suspend fun read(id: String): ByteArray? = null
        override suspend fun write(id: String, bytes: ByteArray) = Unit
        override suspend fun remove(id: String) = Unit
    }
    private val sync = Sync(store, http, "desk-${user.id}", { token }, noFiles)
    private val busy = Mutex()
    private var looked = 0L
    private val waitUntil = HashMap<String, Long>()

    suspend fun act(action: String, q: JsonObject, zoneId: String?): JsonElement = busy.withLock {
        zone = runCatching { TimeZone.of(zoneId!!) }.getOrDefault(TimeZone.currentSystemDefault())
        refresh(force = action == "refresh")
        val (result, changed) = try {
            answer(action, q)
        } catch (e: BookException) { throw Refused(400, e.message!!) } catch (e: IllegalStateException) { throw Refused(400, e.message ?: "That isn't possible.") } catch (e: IllegalArgumentException) { throw Refused(400, "Not readable: ${e.message}") }
        if (changed) {
            store.links().filter { store.dirtyCount(it.companyId) > 0 }.forEach { l ->
                exchange(l.companyId)
                val refused = store.refused(l.companyId)
                if (refused.isNotEmpty()) {
                    refused.forEach { (e, _) -> store.dropRefused(e) }
                    exchange(l.companyId)
                    throw Refused(403, refused.map { it.second }.distinct().joinToString(" "))
                }
            }
        }
        result
    }

    private suspend fun refresh(force: Boolean) {
        val now = Auth.now()
        if (!force && now - looked < 3_000) return
        looked = now
        val session = session()
        store.saveConnection(Connection("home", url, user.id, user.username))
        val current = session.companies.associateBy { it.companyId }
        store.links().filter { it.companyId !in current }.forEach { store.removeCompany(it.companyId) }
        session.companies.forEach { c ->
            if (store.link(c.companyId) == null) {
                store.saveLink(Link(c.companyId, "home", c.memberId, c.access, 0, "", 0, "", null))
                store.saveKeepRules(c.companyId, KeepRules(years = null))
            }
            if (force || now >= (waitUntil[c.companyId] ?: 0)) exchange(c.companyId)
        }
    }

    private suspend fun exchange(company: String) {
        try {
            sync.run(company, heavy = false)
            waitUntil.remove(company)
        } catch (e: Exception) {
            // The other server is away: show what we have, keep what was changed, and don't make every page wait for it.
            waitUntil[company] = Auth.now() + 60_000
            log.info("Couldn't bring {} up to date: {}", company, e.message)
        }
    }

    private fun session(): Session = db.tx { c -> auth.describe(c, user.id) }

    // ---- Questions and changes

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
    private fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.flag(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.texts(k: String): List<String> = (this[k] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
    private fun JsonObject.rows(k: String): List<JsonObject> = (this[k] as? JsonArray)?.map { it.jsonObject }.orEmpty()

    private fun out(e: Entity?): JsonElement = if (e == null) JsonNull else JsonObject(toJson(e.table, e.values) + mapOf("id" to JsonPrimitive(e.id), "company_id" to JsonPrimitive(e.companyId)))
    private fun out(list: List<Entity>) = JsonArray(list.map(::out))
    private fun obj(vararg p: Pair<String, Any?>): JsonObject = JsonObject(p.associate { (k, v) -> k to any(v) })
    private fun any(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is JsonElement -> v
        is Entity -> out(v)
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to any(x) })
        is List<*> -> JsonArray(v.map(::any))
        else -> JsonPrimitive(v.toString())
    }

    /** A row sent by the browser on top of what is stored, so columns it doesn't know stay as they are. */
    private fun <E : Entity> into(t: TableDef<E>, json: JsonObject): E {
        val id = json.str("id") ?: newId()
        val company = json.str("company_id") ?: throw IllegalArgumentException("which company?")
        require(isUuid(id)) { "not an id" }
        checkNotNull(store.link(company)) { "You don't have access to this company." }
        val old = store.get(t, id)
        val e = if (old == null) t.new(company, id) else t.copy(old)
        check(e.companyId == company) { "A record can't move to another company." }
        // What the page had when it was opened comes along as _was; only what was changed on it counts.
        val was = if (old == null) null else json["_was"] as? JsonObject
        e.values.putAll(fromJson(t, JsonObject(json.filter { (k, v) -> k != "_was" && (was == null || was[k] != v) })) - setOf("created_at", "updated_at", "deleted_at"))
        return e
    }

    private fun <E : Entity> need(t: TableDef<E>, id: String?): E =
        store.get(t, id)?.takeIf { it.deletedAt == null && store.link(it.companyId) != null } ?: throw Refused(404, "This doesn't exist any more.")

    private fun companies(q: JsonObject): List<String> = store.links().map { it.companyId }.let { all -> q.texts("companies").ifEmpty { all }.filter { it in all } }

    /** The answer, and whether something was changed that should go to the server now. */
    private suspend fun answer(action: String, q: JsonObject): Pair<JsonElement, Boolean> = when (action) {
        "refresh", "state" -> state() to false
        "rows" -> {
            val t = Tables.byName(q.str("table") ?: "") ?: throw Refused(404, "No such list.")
            val match = (q["match"] as? JsonObject).orEmpty().filterKeys { t.column(it) != null }
            val where = match.keys.joinToString(" AND ") { "\"$it\" = ?" }.ifEmpty { "1=1" }
            out(store.of(t, companies(q), where, match.values.map { v -> v.jsonPrimitive.let { it.longOrNull ?: it.contentOrNull } })) to false
        }
        "save" -> {
            val t = Tables.byName(q.str("table") ?: "") ?: throw Refused(404, "No such list.")
            val e = into(t, q["row"]!!.jsonObject)
            when (e) {
                is TimeEntry -> {
                    val old = store.get(Tables.timeEntry, e.id)
                    if (old == null && e.memberId == null) e.memberId = store.link(e.companyId)?.memberId
                    if (old == null || old.partyId != e.partyId || old.workOrderId != e.workOrderId) time.assign(e, e.partyId, e.workOrderId, e.projectId)
                    time.save(e)
                }
                is Txn, is Document, is Line, is TxnSplit -> throw Refused(400, "This is saved as a whole.")
                else -> store.save(e)
            }
            out(e) to true
        }
        "delete" -> {
            val e = need(Tables.byName(q.str("table") ?: "") ?: throw Refused(404, "No such list."), q.str("id"))
            deleting.delete(e)
            JsonNull to true
        }
        "deleteAll" -> {
            val t = Tables.byName(q.str("table") ?: "") ?: throw Refused(404, "No such list.")
            val list = q.texts("ids").map { need(t, it) }
            val problems = deleting.all(list)
            obj("deleted" to list.size - problems.size, "problems" to problems) to true
        }
        "vcard" -> q.texts("ids").map { need(Tables.party, it) }.let { l -> obj("name" to People.fileName(l), "text" to People.vcards(l)) to false }

        "document" -> {
            val d = need(Tables.document, q.str("id"))
            obj(
                "document" to d, "lines" to out(documents.lines(d.id)), "payments" to out(documents.payments(d.id)), "paid" to documents.paidCents(d),
                "next" to DocKind.of(d.type).next.map { mapOf("type" to it, "label" to DocKind.of(it).label) },
                "time" to if (d.type == DocType.WORK_ORDER) out(store.of(Tables.timeEntry, listOf(d.companyId), "work_order_id = ?", listOf(d.id), "start_at")) else JsonArray(emptyList()),
                "expenses" to if (d.type == DocType.WORK_ORDER) out(store.of(Tables.txn, listOf(d.companyId), "work_order_id = ?", listOf(d.id), "date")) else JsonArray(emptyList()),
                "unbilled" to if (d.type == DocType.WORK_ORDER) billing.unbilledValue(d, periods) else null,
                "duplicate" to documents.numberTaken(d),
                "made" to out(store.of(Tables.document, listOf(d.companyId), "source_id = ?", listOf(d.id))),
            ) to false
        }
        "newDocument" -> {
            val c = q.str("company") ?: throw Refused(400, "Pick a company.")
            obj("document" to documents.new(c, q.str("type")!!) {
                partyId = q.str("party_id"); projectId = q.str("project_id"); assetId = q.str("asset_id")
                store.get(Tables.asset, assetId)?.let { a -> meterUnit = a.meterUnit.ifEmpty { Units.of(store.get(Tables.company, c)).distance } }
            }, "lines" to JsonArray(emptyList())) to false
        }
        "convert" -> documents.convert(need(Tables.document, q.str("id")), q.str("type")!!).let { (d, l) -> obj("document" to d, "lines" to out(l)) } to false
        "saveDocument" -> {
            val d = into(Tables.document, q["document"]!!.jsonObject)
            val lines = q.rows("lines").map { into(Tables.line, JsonObject(it + ("company_id" to JsonPrimitive(d.companyId)))).recalculate() }
            documents.checkTax(d)
            documents.save(d, lines)
            out(d) to true
        }
        // Another tax or customer was picked on the page: what that does to the document, without saving it.
        "retax" -> {
            val d = into(Tables.document, q["document"]!!.jsonObject)
            val lines = q.rows("lines").map { into(Tables.line, JsonObject(it + ("company_id" to JsonPrimitive(d.companyId)))) }
            documents.retax(d, lines, if (q.flag("usual")) documents.usualTax(d.companyId, d.partyId) else d.taxRateId)
            documents.setDue(d)
            obj("tax_rate_id" to d.taxRateId, "tax_percent" to d.taxPercent, "due_on" to d.dueOn, "taxable" to lines.associate { it.id to if (it.taxable) 1 else 0 }) to false
        }
        "accounting" -> obj("ways" to Accounting.entries.map { mapOf("key" to it.key, "label" to it.label, "hint" to it.hint, "warning" to Accounting.warning(it)) }, "example" to Accounting.EXAMPLE, "choosing" to Accounting.CHOOSING) to false
        "years" -> any(store.yearsToClose(need(Tables.company, q.str("company")).id, today(), zone)) to false
        "units" -> need(Tables.company, q.str("company")).let { c -> any(Units.entries.map { mapOf("key" to it.key, "label" to it.label, "hint" to it.hint, "warning" to it.warning(c)) }) to false }
        "setUnits" -> {
            val c = need(Tables.company, q.str("company"))
            if (store.link(c.id)?.accessRules()?.edit(Area.Admin) != true) throw Refused(403, "You don't have permission to change company settings.")
            books.setUnits(c.id, Units.entries.firstOrNull { it.key == q.str("units") } ?: throw Refused(400, "Unknown units."))
            JsonObject(emptyMap()) to true
        }
        "closeYear" -> {
            val c = need(Tables.company, q.str("company"))
            if (store.link(c.id)?.accessRules()?.edit(Area.Admin) != true) throw Refused(403, "You don't have permission to change company settings.")
            store.closeYear(c.id, q.long("year")!!.toInt(), q.flag("close"), today())
            JsonNull to true
        }
        "history" -> {
            val c = need(Tables.company, q.str("company"))
            val got = try { sync.history(c.id, q.long("before") ?: 0) } catch (e: ServerException) { throw Refused(e.status, e.message!!) } catch (e: java.io.IOException) { throw Refused(502, "The server can't be reached right now.") }
            obj(
                "next" to (got?.next ?: 0L),
                "entries" to got?.let { History.tell(it, c.currency, zone) }.orEmpty().map { h ->
                    mapOf("id" to h.version, "at" to h.at, "who" to h.who, "web" to h.web, "kind" to h.kind, "title" to h.title, "action" to h.action, "lines" to h.lines)
                },
            ) to false
        }
        "invoiceSources" -> {
            val c = q.str("company")!!
            val orders = store.of(Tables.document, listOf(c), "type = 'work_order' AND status NOT IN ('invoiced', 'cancelled')", order = "date")
            val loose = billing.unbilledTime(c, "work_order_id IS NULL", emptyList())
            obj("orders" to orders.map { mapOf("document" to it, "value" to billing.unbilledValue(it, periods)) }, "time" to out(loose)) to false
        }
        "draftInvoice" -> {
            val c = q.str("company")!!
            val orders = q.texts("orders").map { need(Tables.document, it) }
            val draft = billing.draft(
                c, q.str("party_id"), orders, (q["entries"] as? JsonArray)?.let { q.texts("entries").toSet() },
                LaborLines.entries.firstOrNull { it.name == q.str("style") } ?: LaborLines.PerDay, q.long("markup") ?: 0, periods,
            )
            obj("document" to draft.document, "lines" to out(draft.lines), "timeLines" to draft.timeLines) to false
        }
        "commitInvoice" -> {
            val d = into(Tables.document, q["document"]!!.jsonObject)
            val lines = q.rows("lines").map { into(Tables.line, JsonObject(it + ("company_id" to JsonPrimitive(d.companyId)))).recalculate() }
            documents.setTax(d, d.taxRateId)
            val timeLines = (q["timeLines"] as? JsonObject).orEmpty().mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } }
            timeLines.values.flatten().toSet().forEach { check(need(Tables.timeEntry, it).companyId == d.companyId) { "That time belongs to another company." } }
            billing.commit(InvoiceDraft(d, lines, timeLines, q.texts("orders").map { need(Tables.document, it) }), d, lines, q.flag("close"))
            out(d) to true
        }
        "newPayment" -> out(documents.newPayment(need(Tables.document, q.str("id")))) to false
        "savePayment" -> {
            val t = into(Tables.txn, q["txn"]!!.jsonObject)
            books.problem(t, emptyList())?.let { throw BookException(it) }
            documents.savePayment(need(Tables.document, q.str("id")), t)
            out(t) to true
        }

        "txn" -> need(Tables.txn, q.str("id")).let { t -> obj("txn" to t, "splits" to out(books.splits(t.id))) } to false
        "saveTxn" -> {
            val t = into(Tables.txn, q["txn"]!!.jsonObject)
            books.save(t, q.rows("splits").map { into(Tables.txnSplit, JsonObject(it + ("company_id" to JsonPrimitive(t.companyId)))) })
            out(t) to true
        }
        "balances" -> any(companies(q).fold(emptyMap<String, Long>()) { m, c -> m + books.balances(c) }) to false
        "stock" -> any(companies(q).fold(emptyMap<String, Long>()) { m, c -> m + books.stock(c) }) to false
        "approve" -> {
            val r = into(Tables.receipt, q["receipt"]!!.jsonObject) as Receipt
            out(books.approve(r)) to true
        }
        // Looking at the paper again, or from the other side; the page saves it when the person is done.
        "turn" -> out(books.turn(into(Tables.receipt, q["receipt"]!!.jsonObject), q.str("direction").orEmpty())) to false
        "readAgain" -> out(books.readAgain(into(Tables.receipt, q["receipt"]!!.jsonObject))) to false

        "running" -> obj("entry" to time.running(), "pauses" to out(time.running()?.let { time.pauses(it.id) }.orEmpty())) to false
        "punchIn" -> out(time.punchIn(q.str("company") ?: throw Refused(400, "Pick a company."), q.str("party_id"), q.str("work_order_id"), null, q.long("at") ?: Auth.now())) to true
        "punchOut" -> out(time.punchOut()) to true
        "mirror" -> {
            val l = store.link(q.str("company") ?: "") ?: throw Refused(404, "You don't have access to this company.")
            val to = q.str("to")
            require(to == null || to != l.companyId && store.link(to) != null) { "pick another company of yours" }
            store.saveLink(l.copy(mirrorTo = to))
            JsonNull to false
        }
        "pause" -> { time.pauseOrResume(); JsonNull to true }
        "timesheet" -> {
            val from = LocalDate.parse(q.str("from")!!)
            val to = LocalDate.parse(q.str("to")!!)
            val cs = companies(q)
            val sheet = time.timesheet(cs, from, to, periods)
            val rows = store.of(Tables.timeEntry, cs).associateBy { it.id }
            obj(
                "entries" to sheet.entries(from, to).sortedByDescending { it.start }.map { w ->
                    mapOf("row" to rows[w.id], "seconds" to sheet.entryWorked(w.id).inWholeSeconds, "cents" to sheet.entryAmount(w.id), "status" to w.billingStatus.dbValue)
                },
                "days" to sheet.dayTotals().filterKeys { it >= from && it < to }.map { (d, t) ->
                    mapOf("date" to d, "unbilled" to t.unbilled.inWholeSeconds, "invoiced" to t.invoiced.inWholeSeconds, "paid" to t.paid.inWholeSeconds, "cents" to t.amountCents)
                },
            ) to false
        }

        "saveEvent" -> {
            val e = into(Tables.assetEvent, q["event"]!!.jsonObject)
            books.saveEvent(e, q.str("account_id"), q.flag("money"))
            out(e) to true
        }
        "asset" -> {
            val a = need(Tables.asset, q.str("id"))
            val events = books.events(a.id)
            obj(
                "asset" to a, "events" to out(events), "economy" to Ledgers.economy(events, a.meterUnit, Units.of(store.get(Tables.company, a.companyId))),
                "economyUnit" to Ledgers.economyUnit(a.meterUnit, Units.of(store.get(Tables.company, a.companyId))), "meter" to books.vehicles.meter(a, events),
                "work" to books.vehicles.work(a).map { w -> mapOf("document" to w.document, "cents" to w.cents, "meter" to w.meter, "what" to w.lines.joinToString(", ") { it.description.lines().first() }.take(200)) },
                "plans" to store.list(Tables.servicePlan, "asset_id = ?", listOf(a.id)).map { p -> Reminders.nextService(p).let { (d, m) -> mapOf("plan" to p, "due_on" to d, "due_meter" to m) } },
            ) to false
        }
        "project" -> {
            val p = need(Tables.project, q.str("id"))
            val c = reports.project(p, billing, periods)
            obj(
                "project" to p, "invoiced" to c.invoiced, "purchases" to c.purchases, "labor" to c.labor, "hours" to c.hoursMillis / 3_600_000.0, "cost" to c.cost, "profit" to c.profit, "unbilled" to c.unbilled,
                "documents" to out(store.of(Tables.document, listOf(p.companyId), "project_id = ?", listOf(p.id), "date DESC")),
                "txns" to out(store.of(Tables.txn, listOf(p.companyId), "project_id = ?", listOf(p.id), "date DESC")),
            ) to false
        }
        "summary" -> summary(q) to false
        "reminders" -> any(reminders.all(companies(q)).map { mapOf("title" to it.title, "detail" to it.detail, "table" to it.table, "id" to it.id, "company_id" to it.companyId, "overdue" to it.overdue) }) to false
        else -> throw Refused(404, "Unknown request.")
    }

    private fun state(): JsonObject {
        val s = session()
        return obj(
            "name" to s.name, "username" to s.username, "admin" to s.admin, "today" to today(),
            "companies" to s.companies.map { c ->
                val l = store.link(c.companyId)
                val row = store.get(Tables.company, c.companyId)
                mapOf(
                    "id" to c.companyId, "name" to (row?.name?.ifBlank { null } ?: c.name), "currency" to (row?.currency ?: "$"), "access" to (l?.access ?: c.access), "member_id" to (l?.memberId ?: c.memberId),
                    "via" to c.via, "unsent" to store.dirtyCount(c.companyId), "away" to (c.companyId in waitUntil), "problem" to l?.problem, "last_sync" to l?.lastSync, "mirror_to" to l?.mirrorTo,
                )
            },
        )
    }

    private fun summary(q: JsonObject): JsonObject {
        val cs = companies(q)
        val from = LocalDate.parse(q.str("from")!!)
        val to = LocalDate.parse(q.str("to")!!)
        val (flows, tax) = reports.flows(cs, from.toString(), to.toString())
        val sum = reports.summary(flows, tax)
        val parties = store.of(Tables.party, cs).associate { it.id to it.name }
        val months = generateSequence(LocalDate(from.year, from.monthNumber, 1)) { it.plus(1, DateTimeUnit.MONTH) }.takeWhile { it < to }.take(120).map { m ->
            val key = m.toString().take(7)
            mapOf("month" to key, "income" to flows.filter { it.income && it.date.startsWith(key) }.sumOf { it.cents }, "spending" to flows.filter { !it.income && it.date.startsWith(key) }.sumOf { it.cents })
        }.toList()
        fun top(income: Boolean, by: (com.bookwatch.shared.domain.Flow) -> String) = flows.filter { it.income == income }.groupBy(by).map { (k, l) -> mapOf("name" to k, "cents" to l.sumOf { it.cents }) }.sortedByDescending { it["cents"] as Long }
        val sheet = time.timesheet(cs, from, to, periods)
        return obj(
            "basis" to reports.basis(cs), "income" to sum.income, "spending" to sum.spending, "profit" to sum.profit, "tax" to sum.salesTax, "months" to months,
            "spendingBy" to top(false) { it.category }, "incomeBy" to top(true) { f -> f.partyId?.let { parties[it] } ?: f.category },
            "seconds" to sheet.worked(from, to).inWholeSeconds, "earned" to sheet.amount(from, to),
            "owedToUs" to reports.open(cs, DocType.INVOICE).sumOf { it.second }, "weOwe" to reports.open(cs, DocType.BILL).sumOf { it.second },
        )
    }

    init { log.debug("Desk opened for {}", user.id) }
}
