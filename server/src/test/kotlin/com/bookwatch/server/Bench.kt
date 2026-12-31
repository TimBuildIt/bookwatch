package com.bookwatch.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.shared.access.Role
import com.bookwatch.shared.domain.Books as PhoneBooks
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveConnection
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.Api
import com.bookwatch.shared.sync.FileVault
import com.bookwatch.shared.sync.Invite
import com.bookwatch.shared.sync.InviteRequest
import com.bookwatch.shared.sync.JoinRequest
import com.bookwatch.shared.sync.KeepRules
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.NewCompany
import com.bookwatch.shared.sync.PushRequest
import com.bookwatch.shared.sync.PushResponse
import com.bookwatch.shared.sync.PushRow
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SetupRequest
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.addFile
import com.bookwatch.shared.sync.saveKeepRules
import com.bookwatch.shared.sync.toJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real phones (their own SQLite) against a real server on a real PostgreSQL, over HTTP. */
abstract class Bench {
    val year = todayIso().take(4).toInt()

    class Phone(val url: String) : FileVault {
        val device = newId()
        var skew = 0L
        val store = Store(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)) { System.currentTimeMillis() + skew }
        val saved = HashMap<String, ByteArray>()
        private val tokens = HashMap<String, String>()
        val sync = Sync(store, http, device, { tokens[it] }, this)
        val documents = Documents(store) { todayIso() }
        val books = PhoneBooks(store, documents) { todayIso() }
        val time = TimeBook(store)
        override suspend fun read(id: String) = saved[id]
        override suspend fun write(id: String, bytes: ByteArray) { saved[id] = bytes }
        override suspend fun remove(id: String) { saved.remove(id) }

        fun signIn(s: Session, only: String? = null) {
            tokens[s.userId] = s.token
            store.saveConnection(Connection(s.userId, url, s.userId, s.username))
            s.companies.filter { only == null || it.companyId == only }.forEach { c ->
                if (store.link(c.companyId) == null) store.saveLink(Link(c.companyId, s.userId, c.memberId, c.access, 0, "", 0, "", null))
            }
        }
        fun moveTo(url: String) = store.connections().forEach { store.saveConnection(it.copy(url = url)) }
        fun api(s: Session) = Api(http, url, s.token)
        fun sync(company: String) = runBlocking { sync.run(company, true) }
    }

    fun setup(server: Server, p: Phone): Session = runBlocking {
        Api(http, p.url, "").post("/setup", SetupRequest.serializer(), SetupRequest(server.auth.setupCode, "Owner", "correct horse", "Olive"), Session.serializer())
    }

    /** A server with one company that was started on the owner's phone and then moved there. */
    inner class Shop(port: Int? = null) {
        val server = start(port)
        val owner = Phone(server.second)
        val company: String
        val session: Session
        init {
            session = setup(server.first, owner)
            company = owner.store.createLocalCompany("Shop", "Olive", false).id
            connect()
        }
        private fun connect() = runBlocking {
            val me = owner.store.link(company)!!.memberId!!
            owner.api(session).post("/companies", NewCompany.serializer(), NewCompany(company, me, "Shop"), Session.serializer())
            owner.store.save(owner.store.get(Tables.member, me)!!.apply { userId = session.userId })
            owner.store.markAllUnsent(company)
            owner.signIn(session)
            owner.store.saveLink(owner.store.link(company)!!.copy(connectionId = session.userId, access = ""))
            owner.sync.run(company, true)
        }
        fun ownerPhone() = Phone(owner.url).also { p ->
            p.signIn(runBlocking { p.api(session).post("/login", LoginRequest.serializer(), LoginRequest("owner", "correct horse", p.device), Session.serializer()) })
            p.sync(company)
        }
        fun hire(name: String, access: String): Pair<Phone, Session> = runBlocking {
            val invite = owner.api(session).post("/companies/$company/invites", InviteRequest.serializer(), InviteRequest(name, access), Invite.serializer())
            val p = Phone(owner.url)
            val s = Api(http, p.url, "").post("/join", JoinRequest.serializer(), JoinRequest(invite.code, name, "password $name", name, p.device), Session.serializer())
            p.signIn(s)
            p.sync(company)
            p to s
        }
    }

    companion object {
        private val postgres: EmbeddedPostgres by lazy { EmbeddedPostgres.start() }
        val http = HttpClient(CIO)
        private val count = AtomicInteger()
        private val inboxes = HashMap<Server, File>()
        fun Server.inboxFolder() = inboxes.getValue(this)
        private val names = HashMap<Server, String>()

        /** A copy of the database as it is now; [start] can begin from it. */
        fun Server.backup(): String {
            val name = "b${count.incrementAndGet()}"
            val from = names[this]
            postgres.postgresDatabase.connection.use { c ->
                fun sql(s: String) = c.createStatement().use { it.execute(s) }
                fun sessions() = c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE datname = '$from'").use { it.next(); it.getInt(1) } }
                // A database can only be copied while nobody is connected, and the server's pool reconnects at once.
                sql("ALTER DATABASE $from ALLOW_CONNECTIONS false")
                try {
                    val giveUp = System.currentTimeMillis() + 10_000
                    do { sql("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '$from'"); Thread.sleep(20) } while (sessions() > 0 && System.currentTimeMillis() < giveUp)
                    sql("CREATE DATABASE $name TEMPLATE $from")
                } finally { sql("ALTER DATABASE $from ALLOW_CONNECTIONS true") }
            }
            // The server's pool only checks connections that were idle for half a second; before that it would use a cut one.
            Thread.sleep(700)
            return name
        }

        /** Opens this server's database once more, as a newer version would when it starts. */
        fun Server.reopen() = Db(postgres.getJdbcUrl("postgres", names[this]), "postgres", "")

        /** A fresh server with its own empty database. */
        fun start(fixedPort: Int? = null, backup: String? = null): Pair<Server, String> {
            val name = "t${count.incrementAndGet()}"
            postgres.postgresDatabase.connection.use { it.createStatement().execute("CREATE DATABASE $name" + if (backup == null) "" else " TEMPLATE $backup") }
            val port = fixedPort ?: ServerSocket(0).use { it.localPort }
            val folder = kotlin.io.path.createTempDirectory("bookwatch").toFile()
            val inbox = File(folder, "inbox").apply { mkdirs() }
            val server = Server(Db(postgres.getJdbcUrl("postgres", name), "postgres", ""), null, folder, inbox)
            inboxes[server] = inbox
            names[server] = name
            server.http(port).start(wait = false)
            return server to "http://localhost:$port"
        }
    }
}
