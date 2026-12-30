package com.bookwatch.shared.store

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.ClosedYears
import com.bookwatch.shared.domain.People
import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.Entity
import com.bookwatch.shared.schema.TableDef
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.newId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.datetime.Clock

/**
 * Lets only one thread write at a time, for a database driver that would let two begin and then fail one of them.
 * Android's does this by itself. The same thread may take several turns inside each other.
 */
interface Turns {
    fun <R> take(block: () -> R): R

    object None : Turns { override fun <R> take(block: () -> R): R = block() }
}

/** What a row still has to tell the server. */
class Dirty(val table: TableDef<*>, val row: Entity, val columns: Set<String>?, val version: Long, val mutation: String)

/**
 * The phone's database. All reads and writes go through here, network or not. Every write remembers which columns
 * changed, so sync can send just those and two people changing different things never overwrite each other.
 */
class Store(private val driver: SqlDriver, private val turns: Turns = Turns.None, private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private val transacter = object : TransacterImpl(driver) {}
    private val changed = MutableSharedFlow<Set<String>>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val changes: SharedFlow<Set<String>> get() = changed

    // Only touched inside a write transaction, and SQLite allows one of those at a time.
    private var touched: MutableSet<String>? = null

    init { migrate() }

    // ---- Setting up

    private fun migrate() = transacter.transaction {
        exec("CREATE TABLE IF NOT EXISTS _meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
        // A login on a server. The token is kept in the phone's secure storage, not here.
        exec("CREATE TABLE IF NOT EXISTS _connection (id TEXT NOT NULL PRIMARY KEY, url TEXT NOT NULL, user_id TEXT NOT NULL, username TEXT NOT NULL)")
        // How this device keeps each company. Without a connection the company only lives here.
        exec(
            "CREATE TABLE IF NOT EXISTS _link (company_id TEXT NOT NULL PRIMARY KEY, connection_id TEXT, member_id TEXT, access TEXT NOT NULL DEFAULT '', " +
                "cursor INTEGER NOT NULL DEFAULT 0, keep_from TEXT NOT NULL DEFAULT '', keep_projects TEXT NOT NULL DEFAULT '', last_sync INTEGER NOT NULL DEFAULT 0, " +
                "problem TEXT NOT NULL DEFAULT '', mirror_to TEXT)",
        )
        exec("CREATE TABLE IF NOT EXISTS _carry (company_id TEXT NOT NULL, kind TEXT NOT NULL, key TEXT NOT NULL, amount INTEGER NOT NULL, PRIMARY KEY (company_id, kind, key))")
        exec("CREATE TABLE IF NOT EXISTS _file (id TEXT NOT NULL PRIMARY KEY, company_id TEXT NOT NULL, here INTEGER NOT NULL DEFAULT 0, uploaded INTEGER NOT NULL DEFAULT 0, viewed_at INTEGER NOT NULL DEFAULT 0)")
        var before = 0; var grown = 0
        Tables.all.forEach { t ->
            val have = rows("PRAGMA table_info(\"${t.name}\")", emptyList(), listOf(ColType.Number, ColType.Text)).map { it[1] as String }.toSet()
            val columns = TableDef.SYSTEM + t.columns
            if (have.isEmpty()) grown++ else { before++; if (columns.any { it.name !in have }) grown++ }
            if (have.isEmpty()) {
                exec(
                    "CREATE TABLE \"${t.name}\" (" + columns.joinToString(", ") { "\"${it.name}\" ${sql(it.type, it.nullable, it.default)}" } +
                        ", _version INTEGER NOT NULL DEFAULT 0, _dirty TEXT NOT NULL DEFAULT '', _mutation TEXT NOT NULL DEFAULT '', _error TEXT NOT NULL DEFAULT '', PRIMARY KEY (id))",
                )
                exec("CREATE INDEX \"${t.name}_company\" ON \"${t.name}\"(company_id)")
                exec("CREATE INDEX \"${t.name}_dirty\" ON \"${t.name}\"(_dirty)")
            } else {
                columns.filter { it.name !in have }.forEach { exec("ALTER TABLE \"${t.name}\" ADD COLUMN \"${it.name}\" ${sql(it.type, it.nullable, it.default)}") }
            }
            Tables.indexed[t.name].orEmpty().forEach { exec("CREATE INDEX IF NOT EXISTS \"${t.name}_$it\" ON \"${t.name}\"(\"$it\")") }
        }
        // The version before this one left out what it didn't know, so everything is fetched once more.
        if (before > 0 && grown > 0) exec("UPDATE _link SET cursor = 0")
    }

    private fun sql(type: ColType, nullable: Boolean, default: Any?): String {
        val base = if (type == ColType.Text) "TEXT" else "INTEGER"
        if (nullable) return base
        return "$base NOT NULL DEFAULT " + if (default is String) "'${default.replace("'", "''")}'" else "$default"
    }

    // ---- Raw access

    fun exec(sql: String, args: List<Any?> = emptyList()) {
        turns.take { driver.execute(null, sql, args.size) { args.forEachIndexed { i, a -> bind(i, a) } }.value }
    }

    private fun app.cash.sqldelight.db.SqlPreparedStatement.bind(i: Int, a: Any?) = when (a) {
        null -> bindString(i, null)
        is String -> bindString(i, a)
        is Long -> bindLong(i, a)
        is Int -> bindLong(i, a.toLong())
        is Boolean -> bindLong(i, if (a) 1L else 0L)
        else -> error("Can't store a ${a::class}")
    }

    /** Runs a SELECT; [types] says how to read each result column. */
    fun rows(sql: String, args: List<Any?>, types: List<ColType>): List<List<Any?>> =
        driver.executeQuery(
            null, sql,
            { cursor ->
                val out = ArrayList<List<Any?>>()
                while (cursor.next().value) out += types.mapIndexed { i, t -> if (t == ColType.Text) cursor.getString(i) else cursor.getLong(i) }
                QueryResult.Value(out)
            },
            args.size,
        ) { args.forEachIndexed { i, a -> bind(i, a) } }.value

    fun number(sql: String, vararg args: Any?): Long = rows(sql, args.toList(), listOf(ColType.Number)).firstOrNull()?.get(0) as? Long ?: 0

    /** Everything in [block] is saved together or not at all. */
    private val written = LinkedHashMap<Entity, HashMap<String, Any?>>()

    fun <R> tx(block: () -> R): R {
        if (driver.currentTransaction() != null) return block()
        var names: Set<String> = emptySet()
        var saved: Map<Entity, HashMap<String, Any?>> = emptyMap()
        val result = turns.take {
            transacter.transactionWithResult {
                touched = HashSet()
                written.clear()
                try { block().also { names = touched!!.toSet(); saved = written.toMap() } } finally { touched = null; written.clear() }
            }
        }
        // Only what really got stored counts as known, so an open form can save the same row again and again.
        saved.forEach { (e, values) -> e.loaded = values }
        if (names.isNotEmpty()) changed.tryEmit(names)
        return result
    }

    private fun touch(table: String) { touched?.add(table) ?: changed.tryEmit(setOf(table)) }

    /** Tells the screens something changed that isn't a table of the books (a connection, a sync result). */
    fun poke(name: String = "_link") { changed.tryEmit(setOf(name)) }

    // ---- Rows

    private fun select(t: TableDef<*>) = "SELECT " + (TableDef.SYSTEM + t.columns).joinToString(", ") { "\"${it.name}\"" }
    private fun types(t: TableDef<*>) = (TableDef.SYSTEM + t.columns).map { it.type }
    private fun <E : Entity> read(t: TableDef<E>, row: List<Any?>): E =
        t.of((TableDef.SYSTEM + t.columns).mapIndexed { i, c -> c.name to row[i] }.toMap()).also { it.loaded = HashMap(it.values) }

    /** Rows that aren't deleted. [where] is SQL with ? for [args]. */
    fun <E : Entity> list(t: TableDef<E>, where: String = "1=1", args: List<Any?> = emptyList(), order: String = "created_at"): List<E> =
        rows("${select(t)} FROM \"${t.name}\" WHERE deleted_at IS NULL AND ($where) ORDER BY $order", args, types(t)).map { read(t, it) }

    fun <E : Entity> of(t: TableDef<E>, companies: Collection<String>, where: String = "1=1", args: List<Any?> = emptyList(), order: String = "created_at"): List<E> =
        if (companies.isEmpty()) emptyList()
        else list(t, "company_id IN (${companies.joinToString { "?" }}) AND ($where)", companies.toList() + args, order)

    /** The row, even when it has been deleted (old records still show its name). */
    fun <E : Entity> get(t: TableDef<E>, id: String?): E? =
        if (id == null) null else rows("${select(t)} FROM \"${t.name}\" WHERE id = ?", listOf(id), types(t)).firstOrNull()?.let { read(t, it) }

    /**
     * Saves new rows, and what was changed in others since they were read. Anything that changed behind an open page
     * meanwhile, by a sync or by making an invoice from it, stays, and [entities] get to know about it.
     */
    fun save(vararg entities: Entity) = tx {
        entities.forEach { e ->
            val t = e.table
            val old = get(t, e.id)
            check(old == null || old.companyId == e.companyId) { "A record can't move to another company." }
            val at = now()
            e.values["updated_at"] = at
            if (old == null) {
                guard(e, null)
                e.values["created_at"] = at
                val now = HashMap(e.values)
                insert(e, version = 0, dirty = "*", mutation = newId())
                written[e] = now
            } else {
                e.values["created_at"] = old.createdAt
                val columns = t.columns.map { it.name } + "deleted_at"
                e.loaded?.let { was -> columns.filter { e.values[it] == was[it] }.forEach { e.values[it] = old.values[it]; was[it] = old.values[it] } }
                val now = columns.associateWith { e.values[it] }
                val diff = columns.filter { now[it] != old.values[it] }
                if (diff.isNotEmpty()) {
                    guard(e, old)
                    val before = rows("SELECT _dirty FROM \"${t.name}\" WHERE id = ?", listOf(e.id), listOf(ColType.Text)).first()[0] as String
                    val dirty = if (before == "*") "*" else (before.split(',').filter { it.isNotEmpty() } + diff).distinct().joinToString(",")
                    exec(
                        "UPDATE \"${t.name}\" SET " + diff.joinToString { "\"$it\" = ?" } + ", updated_at = ?, _dirty = ?, _mutation = ?, _error = '' WHERE id = ?",
                        diff.map { now[it] } + listOf(at, dirty, newId(), e.id),
                    )
                }
                written[e] = HashMap(old.values).also { it.putAll(now); it["updated_at"] = at }
            }
            touch(t.name)
            if (old == null || old.values["party_id"] != e.values["party_id"] || old.deletedAt != e.deletedAt) knowParty(e)
        }
    }

    /** A sale makes someone a customer and a purchase a supplier. Without permission to change contacts the server does it. */
    private fun knowParty(e: Entity) {
        val role = People.role(e.table.name, e.values) { get(Tables.document, it)?.values } ?: return
        if (link(e.companyId)?.accessRules()?.edit(Area.Contacts) != true) return
        val party = get(Tables.party, e.values["party_id"] as String)?.takeIf { it.deletedAt == null && it.values[role] != 1L } ?: return
        party.values[role] = 1L
        save(party)
    }

    /** Refuses changes to years that are closed. The server checks the same. */
    private fun guard(e: Entity, old: Entity?) {
        val c = rows("SELECT closed_years, name FROM company WHERE id = ?", listOf(e.companyId), listOf(ColType.Text, ColType.Text)).firstOrNull() ?: return
        ClosedYears.problem(c[0] as String, c[1] as String, e.table, old?.values, e.values) { table, id -> Tables.byName(table)?.let { get(it, id)?.values } }?.let { throw BookException(it) }
    }

    /** Marks rows deleted. They stay as tombstones so the deletion reaches the other devices. */
    fun delete(vararg entities: Entity) = tx {
        entities.forEach { e ->
            val row = get(e.table, e.id) ?: return@forEach
            row.values["deleted_at"] = now()
            save(row)
        }
    }

    fun restore(vararg entities: Entity) = tx {
        entities.forEach { e -> get(e.table, e.id)?.let { it.values["deleted_at"] = null; save(it) } }
    }

    private fun insert(e: Entity, version: Long, dirty: String, mutation: String) {
        val columns = TableDef.SYSTEM + e.table.columns
        exec(
            "INSERT INTO \"${e.table.name}\" (" + columns.joinToString { "\"${it.name}\"" } + ", _version, _dirty, _mutation) VALUES (" + columns.joinToString { "?" } + ", ?, ?, ?)",
            columns.map { e.values[it.name] ?: if (it.nullable) null else it.default } + listOf(version, dirty, mutation),
        )
    }

    // ---- For the screens

    /** [query]'s result now and again whenever one of [tables] changes. */
    fun <R> watch(vararg tables: String, on: CoroutineDispatcher, query: () -> R): Flow<R> =
        changed.onSubscription { emit(tables.toSet()) }.filter { names -> names.any { it in tables } }.map { query() }.flowOn(on)

    // ---- For sync

    fun dirty(company: String, limit: Int): List<Dirty> {
        val out = ArrayList<Dirty>()
        for (t in Tables.all) {
            if (out.size >= limit) break
            rows(
                "${select(t)}, _version, _dirty, _mutation FROM \"${t.name}\" WHERE company_id = ? AND _dirty != '' AND _error = '' ORDER BY updated_at LIMIT ${limit - out.size}",
                listOf(company), types(t) + listOf(ColType.Number, ColType.Text, ColType.Text),
            ).forEach { r ->
                val n = r.size
                val names = r[n - 2] as String
                out += Dirty(t, read(t, r), if (names == "*") null else names.split(',').toSet(), r[n - 3] as Long, r[n - 1] as String)
            }
        }
        return out
    }

    fun dirtyCount(company: String): Long = Tables.all.sumOf { number("SELECT COUNT(*) FROM \"${it.name}\" WHERE company_id = ? AND _dirty != ''", company) }

    /** Rows the server refused, with its reason. They stay on this device until they are fixed or undone. */
    fun refused(company: String): List<Pair<Entity, String>> = Tables.all.flatMap { t ->
        rows("${select(t)}, _error FROM \"${t.name}\" WHERE company_id = ? AND _error != ''", listOf(company), types(t) + ColType.Text)
            .map { read(t, it) to it.last() as String }
    }

    /** The server has [mutation]. If the row was changed again meanwhile, that newer change stays queued. */
    fun acknowledge(table: String, id: String, mutation: String, version: Long) {
        exec("UPDATE \"$table\" SET _dirty = '', _mutation = '', _error = '', _version = ? WHERE id = ? AND _mutation = ?", listOf(version, id, mutation))
        // Changed again while sending: the row exists on the server now, so it is no longer "all new" but resending all of it is safe.
        exec("UPDATE \"$table\" SET _version = ? WHERE id = ? AND _version < ?", listOf(version, id, version))
        touch(table)
    }

    fun refuse(table: String, id: String, mutation: String, reason: String) {
        exec("UPDATE \"$table\" SET _error = ? WHERE id = ? AND _mutation = ?", listOf(reason.ifEmpty { "Refused by the server" }, id, mutation))
        touch(table)
    }

    fun retryRefused(company: String) = tx {
        Tables.all.forEach { exec("UPDATE \"${it.name}\" SET _error = '' WHERE company_id = ? AND _error != ''", listOf(company)); touch(it.name) }
    }

    /** Gives up a refused change: a new row is removed, a changed one is fetched again ([Store.rewind]). */
    fun dropRefused(e: Entity) = tx {
        exec("DELETE FROM \"${e.table.name}\" WHERE id = ? AND _version = 0", listOf(e.id))
        exec("UPDATE \"${e.table.name}\" SET _dirty = '', _mutation = '', _error = '', _version = 0 WHERE id = ?", listOf(e.id))
        touch(e.table.name)
        rewind(e.companyId)
    }

    /** The next sync fetches everything again. Nothing local is lost; unsent changes stay queued. */
    fun rewind(company: String) { exec("UPDATE _link SET cursor = 0 WHERE company_id = ?", listOf(company)) }

    /** A row from the server. Columns changed here and not sent yet keep the local value. */
    fun receive(t: TableDef<*>, company: String, id: String, values: Map<String, Any?>, version: Long) {
        val meta = rows("SELECT _dirty, _version, company_id FROM \"${t.name}\" WHERE id = ?", listOf(id), listOf(ColType.Text, ColType.Number, ColType.Text)).firstOrNull()
        val columns = (TableDef.SYSTEM + t.columns).filter { it.name != "id" && it.name != "company_id" && it.name in values }
        if (meta == null) {
            val e = t.of(values + mapOf("id" to id, "company_id" to company))
            insert(e, version, "", "")
        } else {
            // Another server must never be able to change this company's rows, whatever ids it sends.
            if (meta[2] != company) return
            val dirty = meta[0] as String
            if (dirty == "*" && meta[1] as Long == 0L) return
            val keep = if (dirty == "*") t.columns.map { it.name }.toSet() + "deleted_at" else dirty.split(',').toSet()
            val set = columns.filter { it.name !in keep }
            exec(
                "UPDATE \"${t.name}\" SET " + set.joinToString("") { "\"${it.name}\" = ?, " } + "_version = ? WHERE id = ?",
                set.map { values[it.name] ?: if (it.nullable) null else it.default } + listOf(version, id),
            )
        }
        touch(t.name)
    }

    /** Removes server-backed rows from this device only. Never touches unsent changes. */
    fun forget(company: String, table: String, where: String, args: List<Any?>) {
        exec("DELETE FROM \"$table\" WHERE company_id = ? AND _dirty = '' AND ($where)", listOf(company) + args)
        touch(table)
    }

    /** Changes made here are on top of [version] from now on. */
    fun based(table: String, id: String, version: Long) = exec("UPDATE \"$table\" SET _version = ? WHERE id = ?", listOf(version, id))

    /** Queues all of a row again, for a server that lost it ([version] 0) or has it as it was before. */
    fun sendAgain(table: String, id: String, version: Long) =
        exec("UPDATE \"$table\" SET _dirty = '*', _version = ?, _error = '', _mutation = ? WHERE id = ?", listOf(version, newId(), id))

    fun markAllUnsent(company: String) = tx {
        Tables.all.forEach { t ->
            rows("SELECT id FROM \"${t.name}\" WHERE company_id = ?", listOf(company), listOf(ColType.Text)).forEach { r ->
                exec("UPDATE \"${t.name}\" SET _dirty = '*', _version = 0, _error = '', _mutation = ? WHERE id = ?", listOf(newId(), r[0]))
            }
        }
    }

    /** Takes a company off this device. The caller makes sure nothing unsent is lost. */
    fun removeCompany(company: String) = tx {
        Tables.all.forEach { exec("DELETE FROM \"${it.name}\" WHERE company_id = ?", listOf(company)); touch(it.name) }
        listOf("_link", "_carry", "_file").forEach { exec("DELETE FROM $it WHERE company_id = ?", listOf(company)) }
        touch("_link")
    }

    fun meta(key: String): String? = rows("SELECT value FROM _meta WHERE key = ?", listOf(key), listOf(ColType.Text)).firstOrNull()?.get(0) as String?
    fun setMeta(key: String, value: String) = exec("INSERT OR REPLACE INTO _meta (key, value) VALUES (?, ?)", listOf(key, value))
}
