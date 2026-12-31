package com.bookwatch.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.desk.Desk
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.store.saveConnection
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.FileVault
import com.bookwatch.shared.sync.KeepRules
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.saveKeepRules
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The web pages of everyone signed in. */
class Desks(private val auth: Auth, private val db: Db, private val folder: File) {
    private val http = HttpClient(CIO)
    private val open = ConcurrentHashMap<String, WebDesk>()
    @Volatile var port = 8080

    fun of(user: User): WebDesk = open.computeIfAbsent(user.id) { WebDesk(user, auth, db, http, "http://127.0.0.1:$port", File(folder.apply { mkdirs() }, "${user.id}.db")) }
}

/**
 * One person's web pages on the server. Their database is a copy kept up to date by the same sync the phone uses, so
 * permissions are checked in one place, and companies on other servers keep working here while those servers are away.
 * The copy may be deleted.
 */
class WebDesk(private val user: User, private val auth: Auth, private val db: Db, http: HttpClient, private val url: String, file: File) :
    Desk(Store(JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}"))) {
    private val log = LoggerFactory.getLogger("bookwatch.desk")
    private val token by lazy { auth.deskToken(user.id) }

    // Files go straight between the browser and the server; this copy never holds any.
    private val noFiles = object : FileVault {
        override suspend fun read(id: String): ByteArray? = null
        override suspend fun write(id: String, bytes: ByteArray) = Unit
        override suspend fun remove(id: String) = Unit
    }
    override val sync = Sync(store, http, "desk-${user.id}", { token }, noFiles) { by }
    private var looked = 0L
    private val waitUntil = HashMap<String, Long>()

    override fun session(): Session = db.tx { c -> auth.describe(c, user.id) }
    override fun away(company: String) = company in waitUntil

    /** The page is told right away when the server refuses something, and gets back what was there. */
    override suspend fun changed() = store.links().filter { store.dirtyCount(it.companyId) > 0 }.forEach { l ->
        exchange(l.companyId)
        val refused = store.refused(l.companyId)
        if (refused.isNotEmpty()) {
            refused.forEach { (e, _) -> store.dropRefused(e) }
            exchange(l.companyId)
            throw Refused(403, refused.map { it.second }.distinct().joinToString(" "))
        }
    }

    override suspend fun refresh(force: Boolean) {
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
}
