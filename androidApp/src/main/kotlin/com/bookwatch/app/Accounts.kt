package com.bookwatch.app

import android.os.Build
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.deleteConnection
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.store.saveConnection
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.AcceptRequest
import com.bookwatch.shared.sync.Api
import com.bookwatch.shared.sync.Health
import com.bookwatch.shared.sync.JoinRequest
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.NewCompany
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SetupRequest
import com.bookwatch.shared.sync.unsent
import java.net.URI

/** Logins on servers and which company lives where. */
class Accounts(private val core: Core) {
    private val store get() = core.store
    private val deviceName get() = "${Build.MANUFACTURER} ${Build.MODEL}".take(60)

    suspend fun health(url: String): Health = Api(core.http, checkAddress(url), "").get("/health", Health.serializer())

    suspend fun login(url: String, username: String, password: String) = Api(core.http, checkAddress(url), "").let { it.server to it.post("/login", LoginRequest.serializer(), LoginRequest(username.trim(), password, core.device.id, deviceName), Session.serializer()) }.let { (u, s) -> keep(u, s) }
    suspend fun join(url: String, code: String, name: String, username: String, password: String) = Api(core.http, checkAddress(url), "").let { it.server to it.post("/join", JoinRequest.serializer(), JoinRequest(code.trim(), username.trim(), password, name.trim(), core.device.id, deviceName), Session.serializer()) }.let { (u, s) -> keep(u, s) }
    suspend fun setup(url: String, code: String, name: String, username: String, password: String) {
        Api(core.http, checkAddress(url), "").post("/setup", SetupRequest.serializer(), SetupRequest(code.trim(), username.trim(), password, name.trim()), Session.serializer())
        login(url, username, password)
    }
    suspend fun accept(c: Connection, code: String) = keep(c.url, core.sync.api(c).post("/accept", AcceptRequest.serializer(), AcceptRequest(code.trim()), Session.serializer()).copy(token = core.device.token(c.id)!!))

    private fun keep(url: String, s: Session) {
        core.device.saveToken(s.userId, s.token)
        store.saveConnection(Connection(s.userId, url, s.userId, s.username))
        // Signing in by hand brings back companies that were taken off this phone before.
        s.companies.forEach { store.setMeta("left:${it.companyId}", "") }
        add(s)
        core.syncer.now()
    }

    private fun add(s: Session) = s.companies.forEach { c ->
        val old = store.link(c.companyId)
        // A company reachable both directly and through another server keeps the way it has.
        if (old == null && store.meta("left:${c.companyId}").isNullOrEmpty()) store.saveLink(Link(c.companyId, s.userId, c.memberId, c.access, 0, "", 0, "", null))
    }

    /** Companies this login was added to since the last time. */
    suspend fun discover(c: Connection) = add(core.sync.api(c).get("/me", Session.serializer()))

    /** Puts a company that only lives on this phone on a server. Everything in it is then sent there. */
    suspend fun move(company: String, c: Connection) {
        val link = store.link(company)!!
        check(link.connectionId == null) { "This company is on a server already." }
        val name = store.get(Tables.company, company)!!.name
        core.sync.api(c).post("/companies", NewCompany.serializer(), NewCompany(company, link.memberId!!, name), Session.serializer())
        store.tx {
            store.save(store.get(Tables.member, link.memberId)!!.apply { userId = c.userId })
            store.markAllUnsent(company)
            store.saveLink(link.copy(connectionId = c.id, access = com.bookwatch.shared.access.Role.Owner.access))
        }
        core.syncer.now()
    }

    /** Takes a company off this phone. The caller has asked about anything [unsent]. */
    suspend fun leave(company: String) {
        store.setMeta("left:$company", "1")
        store.list(Tables.attachment, "company_id = ?", listOf(company)).forEach { core.vault.remove(it.id) }
        store.removeCompany(company)
    }

    suspend fun signOut(c: Connection) {
        val mine = store.links().filter { it.connectionId == c.id }
        check(mine.sumOf { store.unsent(it) } == 0L) { "Some changes haven't been sent yet. Connect to the server first, so they aren't lost." }
        runCatching { core.sync.api(c).post("/logout", kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.JsonObject(emptyMap()), kotlinx.serialization.json.JsonElement.serializer()) }
        mine.forEach { leave(it.companyId); store.setMeta("left:${it.companyId}", "") }
        core.device.forget(c.id)
        store.deleteConnection(c.id)
    }

    fun connections() = store.connections()

    companion object {
        /** Adds https:// where nothing is said, and refuses to send a password over the internet unprotected. */
        fun checkAddress(text: String): String {
            val t = text.trim().trimEnd('/')
            val u = runCatching { URI(if ("://" in t) t else "https://$t") }.getOrNull()
            require(u != null && !u.host.isNullOrEmpty() && u.scheme in listOf("http", "https") && u.userInfo == null) { "That isn't a server address. It looks like https://books.example.com or http://192.168.1.20:8080." }
            require(u.scheme == "https" || isHome(u.host)) { "Over the internet the address has to start with https://, or others could read your password and books." }
            return u.toString().trimEnd('/')
        }

        fun isHome(host: String): Boolean {
            val h = host.trim('[', ']').lowercase()
            val n = h.split('.').map { it.toIntOrNull() }
            if (n.size == 4 && n.all { it != null && it in 0..255 }) {
                val (a, b) = n.map { it!! }
                return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254 || a == 100 && b in 64..127 // the last is Tailscale
            }
            if (':' in h) return h == "::1" || h.startsWith("fe80") || h.startsWith("fd") || h.startsWith("fc")
            return '.' !in h || listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localhost").any(h::endsWith)
        }
    }
}
