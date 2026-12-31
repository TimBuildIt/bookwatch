package com.bookwatch.server

import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.TableDef
import com.bookwatch.shared.schema.Tables
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.ResultSet

typealias Row = Map<String, Any?>

fun <R> Connection.query(sql: String, vararg args: Any?, read: (ResultSet) -> R): List<R> = prepareStatement(sql).use { s ->
    args.forEachIndexed { i, a -> if (a is List<*>) s.setArray(i + 1, createArrayOf("text", a.toTypedArray())) else s.setObject(i + 1, a) }
    s.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
}

fun Connection.run(sql: String, vararg args: Any?): Int = prepareStatement(sql).use { s ->
    args.forEachIndexed { i, a -> if (a is List<*>) s.setArray(i + 1, createArrayOf("text", a.toTypedArray())) else s.setObject(i + 1, a) }
    s.executeUpdate()
}

/** PostgreSQL. Every table of the books has the same columns as on the phones, plus the version sync works with. */
class Db(url: String, user: String, password: String) : AutoCloseable {
    private val log = LoggerFactory.getLogger("bookwatch.db")
    private val pool = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            maximumPoolSize = 10
            isAutoCommit = false
            // The database container may still be starting.
            initializationFailTimeout = 60_000
        },
    )

    init { tx { migrate(it) } }

    fun <R> tx(block: (Connection) -> R): R = pool.connection.use { c ->
        try { block(c).also { c.commit() } } catch (e: Throwable) { runCatching { c.rollback() }; throw e }
    }

    override fun close() = pool.close()

    /** Choices for the whole server, not for one company. */
    fun setting(name: String): String? = tx { c -> c.query("SELECT value FROM _setting WHERE name = ?", name) { it.getString(1) }.firstOrNull() }
    fun setSetting(name: String, value: String) { tx { c -> c.run("INSERT INTO _setting (name, value) VALUES (?, ?) ON CONFLICT (name) DO UPDATE SET value = EXCLUDED.value", name, value) } }

    private fun migrate(c: Connection) {
        // Two servers starting at once must not both change the tables.
        c.query("SELECT pg_advisory_xact_lock(7264001)") { }
        SERVER_TABLES.forEach { c.run(it) }
        Tables.all.forEach { t ->
            val have = c.query("SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = ?", t.name) { it.getString(1) }.toSet()
            val columns = TableDef.SYSTEM + t.columns
            if (have.isEmpty()) {
                c.run("CREATE TABLE \"${t.name}\" (" + columns.joinToString(", ") { "\"${it.name}\" ${type(it.type, it.nullable, it.default)}" } + ", version BIGINT NOT NULL, PRIMARY KEY (company_id, id))")
            } else columns.filter { it.name !in have }.forEach {
                log.info("Adding {}.{}", t.name, it.name)
                c.run("ALTER TABLE \"${t.name}\" ADD COLUMN \"${it.name}\" ${type(it.type, it.nullable, it.default)}")
            }
            Tables.indexed[t.name].orEmpty().forEach { c.run("CREATE INDEX IF NOT EXISTS \"${t.name}_$it\" ON \"${t.name}\"(company_id, \"$it\")") }
        }
        val done = c.query("SELECT COALESCE(MAX(n), 0) FROM _migration") { it.getInt(1) }.first()
        MIGRATIONS.drop(done).forEachIndexed { i, sql ->
            log.info("Migration {}", done + i + 1)
            sql.forEach { c.run(it) }
            c.run("INSERT INTO _migration (n) VALUES (?)", done + i + 1)
        }
    }

    private fun type(type: ColType, nullable: Boolean, default: Any?): String {
        val base = if (type == ColType.Text) "TEXT" else "BIGINT"
        if (nullable) return base
        return "$base NOT NULL DEFAULT " + if (default is String) "'${default.replace("'", "''")}'" else "$default"
    }

    companion object {
        private val SERVER_TABLES = listOf(
            "CREATE TABLE IF NOT EXISTS _migration (n INT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS _setting (name TEXT PRIMARY KEY, value TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS _user (id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, name TEXT NOT NULL, password TEXT NOT NULL, admin BOOLEAN NOT NULL DEFAULT FALSE, created_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS _token (hash TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES _user(id) ON DELETE CASCADE, device TEXT NOT NULL, device_name TEXT NOT NULL, created_at BIGINT NOT NULL, used_at BIGINT NOT NULL)",
            // Every sign-in, also after it ended; _token only has the ones that still work. The history points here, so rows stay.
            "CREATE TABLE IF NOT EXISTS _session (id TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES _user(id) ON DELETE CASCADE, device TEXT NOT NULL, device_name TEXT NOT NULL, address TEXT NOT NULL DEFAULT '', created_at BIGINT NOT NULL, used_at BIGINT NOT NULL, ended_at BIGINT, ended TEXT NOT NULL DEFAULT '')",
            "CREATE INDEX IF NOT EXISTS _session_user ON _session(user_id, device)",
            // seq counts every change in one company; a row's version is the count when it last changed.
            "CREATE TABLE IF NOT EXISTS _books (company_id TEXT PRIMARY KEY, seq BIGINT NOT NULL DEFAULT 0, created_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS _index (company_id TEXT NOT NULL, tbl TEXT NOT NULL, id TEXT NOT NULL, version BIGINT NOT NULL, PRIMARY KEY (company_id, tbl, id))",
            "CREATE INDEX IF NOT EXISTS _index_version ON _index(company_id, version)",
            // Who changed what, from what, to what. Never deleted.
            "CREATE TABLE IF NOT EXISTS _log (company_id TEXT NOT NULL, version BIGINT NOT NULL, tbl TEXT NOT NULL, id TEXT NOT NULL, member_id TEXT, device TEXT NOT NULL, at BIGINT NOT NULL, received_at BIGINT NOT NULL, changes JSONB NOT NULL, PRIMARY KEY (company_id, version))",
            "CREATE INDEX IF NOT EXISTS _log_row ON _log(company_id, tbl, id, version)",
            "CREATE TABLE IF NOT EXISTS _mutation (company_id TEXT NOT NULL, mutation TEXT NOT NULL, version BIGINT NOT NULL, PRIMARY KEY (company_id, mutation))",
            "CREATE TABLE IF NOT EXISTS _invite (hash TEXT PRIMARY KEY, company_id TEXT NOT NULL, name TEXT NOT NULL, access TEXT NOT NULL, pay_cents BIGINT NOT NULL, expires_at BIGINT NOT NULL, used_by TEXT)",
            // Companies on other servers that someone reaches through their login here. The token is encrypted.
            "CREATE TABLE IF NOT EXISTS _remote (user_id TEXT NOT NULL REFERENCES _user(id) ON DELETE CASCADE, company_id TEXT NOT NULL, url TEXT NOT NULL, name TEXT NOT NULL, member_id TEXT NOT NULL, access TEXT NOT NULL, token TEXT NOT NULL, PRIMARY KEY (user_id, company_id))",
            "CREATE TABLE IF NOT EXISTS _inbox (company_id TEXT NOT NULL, hash TEXT NOT NULL, name TEXT NOT NULL, at BIGINT NOT NULL, PRIMARY KEY (company_id, hash))",
        )

        /** Changes that aren't just a new table or column. Append only; never edit one that has shipped. */
        private val MIGRATIONS: List<List<String>> = listOf(
            // 0.7.0: sign-ins have a name of their own. The web page's own copy of the books ("desk-") isn't one.
            listOf(
                "ALTER TABLE _token ADD COLUMN IF NOT EXISTS session TEXT",
                "ALTER TABLE _log ADD COLUMN IF NOT EXISTS session TEXT",
                "CREATE INDEX IF NOT EXISTS _log_session ON _log(company_id, session, version)",
                "UPDATE _token SET session = md5(hash) WHERE device NOT LIKE 'desk-%'",
                "INSERT INTO _session (id, user_id, device, device_name, created_at, used_at) SELECT session, user_id, device, device_name, created_at, used_at FROM _token WHERE session IS NOT NULL",
            ),
        )
    }
}
