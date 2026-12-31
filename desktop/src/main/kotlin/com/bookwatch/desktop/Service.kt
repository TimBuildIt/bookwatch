package com.bookwatch.desktop

import com.bookwatch.desk.Pages
import com.bookwatch.desk.Reader
import com.bookwatch.desk.Refused
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.sync.API
import com.bookwatch.shared.sync.ApiError
import com.bookwatch.shared.sync.ApiJson
import com.bookwatch.shared.sync.Health
import com.bookwatch.shared.sync.History
import com.bookwatch.shared.sync.Invite
import com.bookwatch.shared.sync.InviteRequest
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.SignIns
import com.bookwatch.shared.sync.UpdateInfo
import com.bookwatch.shared.sync.Updates
import com.bookwatch.shared.sync.unsent
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.slf4j.LoggerFactory
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

const val VERSION = "0.7.0"

/**
 * Hands the page to the window. It only listens to this computer, and only answers a window that was opened with [key],
 * which is new each time BookWatch starts: other programs, other people on this computer and web sites get nothing.
 */
class Service(private val p: Program, private val show: () -> Unit = {}) {
    private val log = LoggerFactory.getLogger("bookwatch.service")
    private val key = ByteArray(32).also(SecureRandom()::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private val local = InetAddress.getByName("127.0.0.1")

    // The same port each time where possible: the browser keeps small settings, like the picked company, per address.
    val port: Int = ((47620..47639).asSequence() + 0).first { n -> n == 0 || runCatching { ServerSocket(n, 1, local).close() }.isSuccess }.let { if (it == 0) ServerSocket(0, 1, local).use { s -> s.localPort } else it }
    val address = "http://127.0.0.1:$port"
    /** What the window opens first. */
    val door = "$address/?key=$key"
    private var server: EmbeddedServer<*, *>? = null

    fun start() { server = embeddedServer(CIO, port = port, host = "127.0.0.1") { page() }.start(wait = false) }
    fun stop() { server?.stop(200, 1_000) }

    private fun same(given: String?) = given != null && MessageDigest.isEqual(given.toByteArray(), key.toByteArray())

    private val guard = createApplicationPlugin("Guard") {
        onCall { call ->
            // A web site could point its own name at this computer; the name it was asked for gives that away.
            if (call.request.header(HttpHeaders.Host) != "127.0.0.1:$port") throw Refused(403, "Not from here.")
            val origin = call.request.header(HttpHeaders.Origin)
            if (origin != null && origin != address) throw Refused(403, "Not from here.")
            val path = call.request.path()
            if (path == "/show" || path == "/" && same(call.request.queryParameters["key"])) return@onCall
            if (!same(call.request.cookies["window"])) throw Refused(403, "Open BookWatch from its own window.")
        }
    }

    private fun obj(vararg v: Pair<String, Any?>) = JsonObject(v.associate { (k, x) -> k to when (x) { is JsonElement -> x; is Boolean -> JsonPrimitive(x); is Number -> JsonPrimitive(x); else -> JsonPrimitive(x?.toString()) } })
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.flag(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
    private suspend fun ApplicationCall.json() = ApiJson.parseToJsonElement(receiveText().ifEmpty { "{}" }) as JsonObject
    private suspend fun ApplicationCall.answer(v: JsonElement = obj()) = respondText(v.toString(), ContentType.Application.Json)
    private suspend fun ApplicationCall.bytes(): ByteArray {
        if ((request.contentLength() ?: 0) > Reader.MAX) throw Refused(413, "That's too big.")
        return receiveChannel().readRemaining(Reader.MAX + 1).readByteArray().also { if (it.size > Reader.MAX) throw Refused(413, "That's too big.") }
    }

    private fun status(): JsonObject {
        val links = p.store.links()
        return obj(
            "servers" to JsonArray(p.store.connections().map { c -> obj("id" to c.id, "url" to c.url, "username" to c.username, "unsent" to links.filter { it.connectionId == c.id }.sumOf { p.store.unsent(it) }) }),
            "companies" to JsonObject(links.associate { it.companyId to JsonPrimitive(it.connectionId) }),
            "refused" to JsonArray(links.flatMap { l -> p.store.refused(l.companyId).map { (e, why) ->
                obj("table" to e.table.name, "id" to e.id, "company" to l.companyId, "why" to why, "title" to (listOf("name", "title", "number", "memo", "note").firstNotNullOfOrNull { (e.values[it] as? String)?.ifBlank { null } } ?: History.kind(e.table.name)))
            } }),
            "folder" to p.folder.absolutePath, "backups" to p.backups.absolutePath,
        )
    }

    private fun server(id: String) = p.store.connections().firstOrNull { it.id == id } ?: throw Refused(404, "This server isn't connected any more.")

    private suspend fun act(what: String, q: JsonObject): JsonElement {
        when (what) {
            "status" -> Unit
            "signIns" -> return ApiJson.encodeToJsonElement(SignIns.serializer(), SignIns(p.sync.signIns(server(q.str("server")))))
            "endSignIns" -> return ApiJson.encodeToJsonElement(SignIns.serializer(), SignIns(p.sync.endSignIns(server(q.str("server")), (q["ids"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content })))
            "create" -> { val id = p.desk.create(q.str("name"), q.str("me"), q.flag("personal")); if (q.str("server").isNotEmpty()) p.accounts.move(id, server(q.str("server"))) }
            "login" -> p.accounts.login(q.str("url"), q.str("username"), q.str("password"))
            "join" -> p.accounts.join(q.str("url"), q.str("code"), q.str("name"), q.str("username"), q.str("password"))
            "accept" -> p.accounts.accept(server(q.str("server")), q.str("code"))
            "move" -> p.accounts.move(q.str("company"), server(q.str("server")))
            "leave" -> p.desk.leave(q.str("company"), q.flag("sure"))
            "signOut" -> p.accounts.signOut(server(q.str("server")))
            "sendAgain" -> { p.store.links().forEach { p.store.retryRefused(it.companyId) }; p.syncer.run() }
            "giveUp" -> { p.store.refused(q.str("company")).firstOrNull { it.first.id == q.str("id") }?.let { p.store.dropRefused(it.first) }; p.syncer.run() }
            else -> throw Refused(404, "Unknown request.")
        }
        return status()
    }

    private fun io.ktor.server.application.Application.page() {
        install(StatusPages) {
            suspend fun ApplicationCall.sorry(status: Int, text: String) = respondText(ApiJson.encodeToString(ApiError.serializer(), ApiError(text)), ContentType.Application.Json, HttpStatusCode.fromValue(status))
            exception<Throwable> { call, e ->
                when (e) {
                    is Refused -> call.sorry(e.status, e.message!!)
                    // Never 401: that is what makes the page ask for a login of its own.
                    is ServerException -> call.sorry(if (e.status == 401) 403 else e.status, e.message!!)
                    is java.io.IOException, is java.nio.channels.UnresolvedAddressException -> call.sorry(502, friendly(e))
                    is BookException, is IllegalStateException, is IllegalArgumentException -> { log.info("Refused: {}", e.toString()); call.sorry(400, e.message ?: "That isn't possible.") }
                    else -> { log.error("Request failed", e); call.sorry(500, "Something went wrong. The file bookwatch.log in ${p.folder} says what.") }
                }
            }
        }
        install(guard)
        routing {
            get("/show") { show(); call.respondText("BookWatch") }
            get("/") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                if (call.request.queryParameters["key"] != null) {
                    call.response.cookies.append(Cookie("window", key, httpOnly = true, path = "/", extensions = mapOf("SameSite" to "Strict")))
                    call.respondRedirect("/"); return@get
                }
                call.response.header("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self'; img-src 'self' blob: data:; object-src blob:; frame-src blob:; frame-ancestors 'none'")
                call.respondBytes(Pages.read("index.html").decodeToString().replace("<html ", "<html data-desktop ").encodeToByteArray(), ContentType.Text.Html)
            }
            get("/{file}") {
                val name = call.parameters["file"]!!
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondBytes(Pages.read(name), Pages.type(name)?.let(ContentType::parse) ?: throw Refused(404, "There is no such page."))
            }
            route(API) {
                get("/health") { call.respondText(ApiJson.encodeToString(Health.serializer(), Health(version = VERSION, setupNeeded = false)), ContentType.Application.Json) }
                get("/updates") {
                    val versions = Updates.changelog(Updates::class.java.getResource(Updates.CHANGELOG)?.readText().orEmpty())
                    call.respondText(ApiJson.encodeToString(UpdateInfo.serializer(), UpdateInfo(VERSION, versions, emptyList(), false, false, null)), ContentType.Application.Json)
                }
                post("/desk/{action}") { val q = call.json(); call.answer(withContext(Dispatchers.IO) { p.desk.act(call.parameters["action"]!!, q, call.request.header("X-Zone")) }) }
                post("/desktop/{what}") { val q = call.json(); call.answer(withContext(Dispatchers.IO) { act(call.parameters["what"]!!, q) }) }
                route("/companies/{company}") {
                    get("/files/{id}") {
                        val company = call.parameters["company"]!!; val id = call.parameters["id"]!!
                        val bytes = withContext(Dispatchers.IO) {
                            if (p.store.link(company) == null || p.store.get(Tables.attachment, id)?.companyId != company) null else p.sync.open(company, id)
                        } ?: throw Refused(404, "This file isn't on this computer, and its server can't be reached right now.")
                        call.response.header("X-Content-Type-Options", "nosniff")
                        call.response.header(HttpHeaders.ContentDisposition, "attachment")
                        call.response.header(HttpHeaders.CacheControl, "no-store")
                        call.respondBytes(bytes, ContentType.Application.OctetStream)
                    }
                    put("/files/{id}") { val b = call.bytes(); withContext(Dispatchers.IO) { p.desk.keep(call.parameters["company"]!!, call.parameters["id"]!!, b) }; call.answer() }
                    put("/inbox") { val b = call.bytes(); withContext(Dispatchers.IO) { p.desk.receipt(call.parameters["company"]!!, java.io.File(call.request.queryParameters["name"].orEmpty()).name.take(200), b) }; call.answer() }
                    post("/invites") {
                        val company = call.parameters["company"]!!; val q = ApiJson.decodeFromString(InviteRequest.serializer(), call.receiveText())
                        val c = p.store.connections().firstOrNull { it.id == p.store.link(company)?.connectionId } ?: throw Refused(400, "To let someone else in, put this company on a server first.")
                        val invite = withContext(Dispatchers.IO) { p.sync.api(c).post("/companies/$company/invites", InviteRequest.serializer(), q, Invite.serializer()) }
                        call.answer(JsonObject((ApiJson.encodeToJsonElement(Invite.serializer(), invite) as JsonObject) + ("address" to JsonPrimitive(c.url))))
                    }
                }
            }
        }
    }
}
