package com.bookwatch.desktop

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.desk.Desk
import com.bookwatch.desk.Reader
import com.bookwatch.desk.Refused
import com.bookwatch.shared.access.Area
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.sync.Accounts
import com.bookwatch.shared.sync.CompanyAccess
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.addFile
import com.bookwatch.shared.sync.unsent
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest

/** Everything behind the window. [news] is called when a sync brought something the page doesn't show yet. */
class Program(val folder: File, secrets: Secrets, private val news: () -> Unit = {}) {
    private val log = LoggerFactory.getLogger("bookwatch")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val driver = JdbcSqliteDriver("jdbc:sqlite:${File(folder.apply { mkdirs() }, "bookwatch.db").absolutePath}?journal_mode=WAL&synchronous=FULL&busy_timeout=15000")
    val store = Store(driver, OneAtATime())
    private val computer = ThisComputer(store.meta("device") ?: newId().also { store.setMeta("device", it) }, secrets)
    val vault = FolderVault(File(folder, "files"))
    val http = HttpClient(Java) {
        followRedirects = false // A login must never be passed on to another address.
        install(HttpTimeout) { connectTimeoutMillis = 12_000; requestTimeoutMillis = 300_000; socketTimeoutMillis = 90_000 }
    }
    val sync = Sync(store, http, computer.id, computer::token, vault)
    val syncer: Syncer = Syncer(store, sync, { accounts }, news)
    val accounts: Accounts = Accounts(store, http, sync, computer, vault) { syncer.now() }
    val reader = Reader()
    val desk = ComputerDesk(this)

    fun start() {
        runCatching { backup() }.onFailure { log.error("The daily copy couldn't be made", it) }
        syncer.start(scope)
        syncer.now()
    }

    fun stop() { scope.cancel(); http.close(); driver.close() }

    val backups = File(folder, "backups")

    /** One copy of the books for each day BookWatch was opened, the last thirty of them. */
    fun backup() {
        val today = File(backups.apply { mkdirs() }, "bookwatch-${todayIso()}.db")
        if (!today.exists()) {
            val part = File(backups, "${newId()}.part")
            try { store.exec("VACUUM INTO ?", listOf(part.absolutePath)); check(part.renameTo(today)) } finally { part.delete() }
        }
        backups.listFiles { f -> f.name.matches(Regex("bookwatch-\\d{4}-\\d\\d-\\d\\d\\.db")) }.orEmpty().sortedByDescending { it.name }.drop(30).forEach { it.delete() }
    }
}

/** The web page of the one person at this computer. Everything is saved here first; servers get it afterwards. */
class ComputerDesk(private val p: Program) : Desk(p.store) {
    override val sync get() = p.sync

    override fun session(): Session {
        val links = store.links(); val c = store.connections().firstOrNull()
        val names = links.associate { l -> l.companyId to store.get(Tables.company, l.companyId)?.name.orEmpty() }
        val me = links.firstNotNullOfOrNull { l -> store.get(Tables.member, l.memberId)?.name?.ifBlank { null } }
        return Session("", c?.userId.orEmpty(), c?.username.orEmpty(), me ?: c?.username.orEmpty(), true, links.map { l -> CompanyAccess(l.companyId, names.getValue(l.companyId).ifBlank { "New company" }, l.memberId.orEmpty(), l.access) })
    }

    override fun away(company: String) = p.syncer.away(company)
    override suspend fun changed() = p.syncer.now()

    /** Only waits for servers when asked to, and not for long; a big first sync goes on by itself. */
    override suspend fun refresh(force: Boolean) { if (force && store.connections().isNotEmpty()) withTimeoutOrNull(15_000) { p.syncer.run() } ?: p.syncer.now() }

    private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** The bytes of a file whose row the page just saved. */
    suspend fun keep(company: String, id: String, bytes: ByteArray) {
        val a = store.get(Tables.attachment, id)?.takeIf { it.companyId == company && it.deletedAt == null } ?: throw Refused(404, "This doesn't exist any more.")
        if (hash(bytes) != a.sha256) throw Refused(422, "The file arrived damaged. Try again.")
        store.addFile(p.vault, company, id, bytes)
        p.syncer.now()
    }

    /** Reads a receipt here, like the phone does, and puts it on the list to approve. */
    suspend fun receipt(company: String, name: String, bytes: ByteArray) {
        val link = store.link(company) ?: throw Refused(403, "You don't have access to this company.")
        if (!link.accessRules().own(Area.Purchasing)) throw Refused(403, "You don't have permission to hand in receipts.")
        if (!Reader.isReceipt(File(name))) throw Refused(415, "Only PDF and picture files can be read.")
        val hash = hash(bytes)
        if (store.of(Tables.receipt, listOf(company), "file_hash = ?", listOf(hash)).isNotEmpty()) throw Refused(409, "This receipt was added before.")
        val temp = File.createTempFile("receipt", "." + File(name).extension)
        val text = try { temp.writeBytes(bytes); p.reader.text(temp, name) } finally { temp.delete() }
        val r = books.suggest(company, text, "web", hash).apply { memberId = link.memberId }
        val a = Tables.attachment.new(company) { ownerTable = "receipt"; ownerId = r.id; this.name = name; mime = Reader.mime(name); size = bytes.size.toLong(); sha256 = hash; date = todayIso() }
        // The file first: a row without its file would be worse than a file without its row.
        store.addFile(p.vault, company, a.id, bytes)
        store.save(r, a)
        p.syncer.now()
    }

    fun create(name: String, me: String, personal: Boolean): String {
        if (name.isBlank() || me.isBlank()) throw Refused(400, "Give the company a name, and yours.")
        return store.createLocalCompany(name.trim(), me.trim(), personal).id
    }

    /** Taking a company off this computer. One that lives nowhere else would be gone, so that has to be said out loud. */
    suspend fun leave(company: String, sure: Boolean) {
        val l = store.link(company) ?: return
        if (l.connectionId == null && !sure) throw Refused(409, "This company is only on this computer.")
        if (store.unsent(l) > 0 && !sure) throw Refused(409, "Some changes haven't been sent to its server yet.")
        p.accounts.leave(company)
    }
}
