package com.bookwatch.server

import com.bookwatch.shared.access.Area
import com.bookwatch.shared.sync.API
import com.bookwatch.shared.sync.AcceptRequest
import com.bookwatch.shared.sync.ApiError
import com.bookwatch.shared.sync.ApiJson
import com.bookwatch.shared.sync.Health
import com.bookwatch.shared.sync.Invite
import com.bookwatch.shared.sync.InviteRequest
import com.bookwatch.shared.sync.JoinRequest
import com.bookwatch.shared.sync.LinkRequest
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.NewCompany
import com.bookwatch.shared.sync.PasswordChange
import com.bookwatch.shared.sync.HistoryRequest
import com.bookwatch.shared.sync.HistoryResponse
import com.bookwatch.shared.sync.PullRequest
import com.bookwatch.shared.sync.PullResponse
import com.bookwatch.shared.sync.PushRequest
import com.bookwatch.shared.sync.PushResponse
import com.bookwatch.shared.sync.RowsRequest
import com.bookwatch.shared.sync.RowsResponse
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SignIns
import com.bookwatch.shared.sync.EndSignIns
import com.bookwatch.shared.sync.SetupRequest
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.request.uri
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import org.slf4j.LoggerFactory
import java.io.File

const val VERSION = "0.7.0"
private const val MAX_JSON = 32L * 1024 * 1024
private val log = LoggerFactory.getLogger("bookwatch")

class Server(val db: Db, setupCode: String?, data: File, inbox: File?) {
    val auth = Auth(db, setupCode)
    val books = Books(db)
    val files = Files(File(data, "files"))
    val reader = Reader()
    val inbox = Inbox(db, files, reader, inbox)

    val remotes = Remotes(db, data)
    val desks = Desks(auth, db, File(data, "web"))
    private val github by lazy { io.ktor.client.HttpClient(io.ktor.client.engine.cio.CIO) }
    val updates = UpdateWatch(System.getenv("UPDATE_CHECK")?.lowercase() != "off") { com.bookwatch.shared.sync.Updates.published(github) }

    fun http(port: Int): EmbeddedServer<*, *> = embeddedServer(CIO, port = port) { api(this@Server) }.also { desks.port = port }
}

fun main() {
    fun env(name: String, default: String? = null) = System.getenv(name)?.takeIf { it.isNotBlank() } ?: default ?: error("Set $name.")
    val url = env("DB_URL", "jdbc:postgresql://db:5432/bookwatch"); val password = env("DB_PASSWORD")
    // Docker starts a container that stopped again and again, which only shows as "starting". The log has to say why.
    val db = try { Db(url, env("DB_USER", "bookwatch"), password) } catch (e: Exception) {
        log.error("BookWatch can't start: {}", databaseTrouble(e, url))
        kotlin.system.exitProcess(1)
    }
    val server = Server(db, System.getenv("SETUP_CODE"), File(env("DATA_DIR", "/data")), File(env("INBOX_DIR", "/inbox")))
    server.inbox.start()
    log.info("BookWatch {} is ready.{}", VERSION, if (server.reader.ocrAvailable) "" else " Pictures of receipts can't be read here (tesseract isn't installed); PDFs with text can.")
    val port = env("PORT", "8080").toInt()
    log.info(whereToOpen(System.getenv("SERVER_URL"), port))
    if (server.auth.setupNeeded()) log.info("First start: open that address and enter the setup code {}", server.auth.setupCode)
    server.http(port).start(wait = true)
}

/** A container only knows its own port, not the address of the computer it runs on, so that one can be set. */
fun whereToOpen(address: String?, port: Int): String = address?.trim()?.takeIf { it.isNotEmpty() }?.let { "Open BookWatch in a browser at $it" }
    ?: ("Open BookWatch in a browser at http://YOUR-SERVER-IP:$port with the address of the computer it runs on (for TrueNAS, the one you open TrueNAS with). " +
        "If the ports line of the YAML has another number on its left side, use that one instead of $port. Set SERVER_URL to show the real address here.")

/** What is wrong with the database, in words that say what to do. */
fun databaseTrouble(e: Throwable, url: String): String {
    val causes = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(10).toList()
    val state = causes.filterIsInstance<java.sql.SQLException>().firstNotNullOfOrNull { x -> x.sqlState?.takeIf { it.isNotEmpty() } }.orEmpty()
    val said = causes.last().message.orEmpty().lines().first()
    return when {
        state == "28P01" || state == "28000" -> "the database refused the password. DB_PASSWORD and POSTGRES_PASSWORD must be the same. PostgreSQL only takes over the password the first time it starts, " +
            "so changing it afterwards has no effect: put the first one back, or, if there is nothing in the books yet, stop the app, empty the db folder and start again."
        state.startsWith("08") -> "the database at $url can't be reached. Look at the log of the db container; often it may not write to its folder."
        else -> "the database answered: $said"
    }
}

private suspend fun ApplicationCall.bytes(max: Long): ByteArray {
    if ((request.contentLength() ?: 0) > max) throw Refused(413, "That's too big.")
    val out = java.io.ByteArrayOutputStream()
    copy(max) { b, n -> out.write(b, 0, n) }
    return out.toByteArray()
}

private suspend fun ApplicationCall.copy(max: Long, write: (ByteArray, Int) -> Unit) {
    val channel = receiveChannel()
    val buffer = ByteArray(65_536)
    var total = 0L
    while (true) {
        val n = channel.readAvailable(buffer, 0, buffer.size)
        if (n < 0) break
        total += n
        if (total > max) throw Refused(413, "That's too big.")
        withContext(Dispatchers.IO) { write(buffer, n) }
    }
}

private suspend fun <T> ApplicationCall.read(s: KSerializer<T>, max: Long = MAX_JSON): T =
    try { ApiJson.decodeFromString(s, bytes(max).decodeToString()) } catch (e: kotlinx.serialization.SerializationException) { throw Refused(400, "Not readable: ${e.message?.lines()?.first()}") }

private suspend fun <T> ApplicationCall.send(s: KSerializer<T>, value: T) = respondText(ApiJson.encodeToString(s, value), ContentType.Application.Json)
private suspend fun ApplicationCall.ok() = respondText("{}", ContentType.Application.Json)
private fun ApplicationCall.token() = request.header(HttpHeaders.Authorization)?.removePrefix("Bearer ")?.trim()

/** Behind a reverse proxy every request comes from the proxy; the last address it added is the one that asked it. */
private fun ApplicationCall.origin(): Origin {
    val direct = request.local.remoteAddress
    val told = request.header("X-Forwarded-For")?.split(',')?.last()?.trim()?.takeIf { a -> a.length <= 60 && a.isNotEmpty() && a.all { it.isLetterOrDigit() || it in ".:[]" } }
    return Origin(request.header(HttpHeaders.UserAgent).orEmpty(), if (told != null && com.bookwatch.shared.sync.Accounts.isHome(direct)) told else direct)
}
private val ApplicationCall.company get() = parameters["company"]!!

fun Application.api(s: Server) {
    install(Compression) { gzip { matchContentType(ContentType.Application.Json, ContentType.Text.Any); } }
    install(StatusPages) {
        exception<Refused> { call, e -> call.respondText(ApiJson.encodeToString(ApiError.serializer(), ApiError(e.message!!)), ContentType.Application.Json, HttpStatusCode.fromValue(e.status)) }
        exception<Throwable> { call, e ->
            log.error("Request failed", e)
            call.respondText(ApiJson.encodeToString(ApiError.serializer(), ApiError("Something went wrong on the server. Its log says what.")), ContentType.Application.Json, HttpStatusCode.InternalServerError)
        }
    }
    suspend fun <R> io(block: () -> R): R = withContext(Dispatchers.IO) { block() }
    suspend fun user(call: ApplicationCall) = io { s.auth.user(call.token(), call.origin()) }

    routing {
        get("/") {
            call.response.header("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self'; img-src 'self' blob: data:; object-src blob:; frame-src blob:; frame-ancestors 'none'")
            call.response.header(HttpHeaders.CacheControl, "no-cache")
            call.respondBytes(page("index.html"), ContentType.Text.Html)
        }
            get("/{file}") {
                val type = com.bookwatch.desk.Pages.type(call.parameters["file"]!!)?.let(ContentType::parse) ?: throw Refused(404, "There is no such page.")
                call.response.header("X-Content-Type-Options", "nosniff")
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                call.respondBytes(page(call.parameters["file"]!!), type)
            }

        route(API) {
            get("/health") { call.send(Health.serializer(), Health(version = VERSION, setupNeeded = io { s.auth.setupNeeded() })) }
            post("/setup") { val q = call.read(SetupRequest.serializer(), 10_000); call.send(Session.serializer(), io { s.auth.setup(q.code, q.username, q.password, q.name, "web", call.origin()) }) }
            post("/login") { val q = call.read(LoginRequest.serializer(), 10_000); call.send(Session.serializer(), io { s.auth.login(q.username, q.password, q.device, q.deviceName, call.origin()) }) }
            post("/join") { val q = call.read(JoinRequest.serializer(), 10_000); call.send(Session.serializer(), io { s.auth.join(q.code, q.username, q.password, q.name, q.device, q.deviceName, call.origin()) }) }
            post("/accept") { val u = user(call); val q = call.read(AcceptRequest.serializer(), 10_000); call.send(Session.serializer(), io { s.auth.accept(u.id, q.code) }) }
            get("/me") { val u = user(call); call.send(Session.serializer(), io { s.db.tx { c -> s.auth.describe(c, u.id) } }) }
            post("/password") { val u = user(call); val q = call.read(PasswordChange.serializer(), 10_000); io { s.auth.changePassword(u, q.current, q.new) }; call.ok() }
            post("/logout") { user(call); val t = call.token()!!; io { s.auth.logout(t) }; call.ok() }
            get("/sessions") { val u = user(call); call.send(SignIns.serializer(), io { SignIns(s.auth.signIns(u)) }) }
            post("/sessions/end") { val u = user(call); val q = call.read(EndSignIns.serializer(), 200_000); call.send(SignIns.serializer(), io { s.auth.endSignIns(u, q.ids); SignIns(s.auth.signIns(u)) }) }
            post("/companies") { val u = user(call); val q = call.read(NewCompany.serializer(), 10_000); io { s.books.create(u, q.id, q.memberId, q.name) }; call.send(Session.serializer(), io { s.db.tx { c -> s.auth.describe(c, u.id) } }) }

            post("/links") { val u = user(call); val q = call.read(LinkRequest.serializer(), 10_000); io { s.remotes.link(u, q) }; call.send(Session.serializer(), io { s.db.tx { c -> s.auth.describe(c, u.id) } }) }
            delete("/links/{company}") { val u = user(call); val c = call.company; io { s.remotes.unlink(u, c) }; call.ok() }
            get("/updates") { val u = user(call); call.send(com.bookwatch.shared.sync.UpdateInfo.serializer(), s.updates.info(u.admin, call.request.queryParameters["now"] == "1", io { s.db.setting("update_check") } != "off")) }
            put("/updates") {
                val u = user(call); if (!u.admin) throw Refused(403, "Only someone in charge of this server can change that.")
                val q = call.read(com.bookwatch.shared.sync.UpdateChoice.serializer(), 1_000); io { s.db.setSetting("update_check", if (q.auto) "on" else "off") }; call.ok()
            }
            post("/desk/{action}") {
                val u = user(call); val q = call.read(kotlinx.serialization.json.JsonObject.serializer())
                val answer = withContext(Dispatchers.IO) { s.desks.of(u).act(call.parameters["action"]!!, q, call.request.header("X-Zone"), u.session.orEmpty()) }
                call.respondText(answer.toString(), ContentType.Application.Json)
            }

            route("/companies/{company}") {
                // A company on another server this person linked: pass the request on and the answer back.
                install(createRouteScopedPlugin("PassOn") {
                    onCall { call -> passOn(call, s) }
                })
                post("/push") {
                    val u = user(call); val q = call.read(PushRequest.serializer())
                    if (q.rows.size > 1000) throw Refused(413, "Too many changes at once.")
                    call.send(PushResponse.serializer(), io { s.db.tx { c -> s.books.push(c, s.auth.seat(c, u, call.company), q) } })
                }
                post("/pull") { val u = user(call); val q = call.read(PullRequest.serializer(), 1_000_000); call.send(PullResponse.serializer(), io { s.db.tx { c -> s.books.pull(c, s.auth.seat(c, u, call.company), q) } }) }
                post("/rows") { val u = user(call); val q = call.read(RowsRequest.serializer(), 1_000_000); call.send(RowsResponse.serializer(), io { s.db.tx { c -> s.books.rows(c, s.auth.seat(c, u, call.company), q) } }) }

                post("/history") { val u = user(call); val q = call.read(HistoryRequest.serializer(), 10_000); call.send(HistoryResponse.serializer(), io { s.db.tx { c -> s.books.history(c, s.auth.seat(c, u, call.company), q) } }) }

                post("/invites") {
                    val u = user(call); val q = call.read(InviteRequest.serializer(), 10_000)
                    val (code, expires) = io {
                        val seat = s.db.tx { c -> s.auth.seat(c, u, call.company) }
                        if (!seat.access.edit(Area.Admin)) throw Refused(403, "You don't have permission to invite people.")
                        s.auth.invite(seat, q.name, q.access, q.payCents)
                    }
                    call.send(Invite.serializer(), Invite(code, q.name, q.access, expires))
                }

                get("/files/{id}") {
                    val u = user(call); val id = call.parameters["id"]!!
                    io { s.db.tx { c -> s.books.attachment(c, s.auth.seat(c, u, call.company), id, write = false) } }
                    val f = s.files.file(call.company, id)
                    if (!f.isFile) throw Refused(404, "This file hasn't arrived on the server yet.")
                    // Never shown by a browser as a page: what's in it came from someone else.
                    call.response.header("X-Content-Type-Options", "nosniff")
                    call.response.header(HttpHeaders.ContentDisposition, "attachment")
                    call.response.header(HttpHeaders.CacheControl, "private, no-store")
                    call.respondFile(f) { }
                }
                put("/files/{id}") {
                    val u = user(call); val id = call.parameters["id"]!!; val company = call.company
                    val a = io { s.db.tx { c -> s.books.attachment(c, s.auth.seat(c, u, company), id, write = true) } }
                    val temp = io { File.createTempFile("upload", null) }
                    try {
                        temp.outputStream().use { out -> call.copy(Inbox.MAX) { b, n -> out.write(b, 0, n) } }
                        io {
                            val hash = temp.inputStream().use { i -> val d = java.security.MessageDigest.getInstance("SHA-256"); val b = ByteArray(65_536); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) }; d.digest().joinToString("") { "%02x".format(it) } }
                            if (hash != a["sha256"]) throw Refused(422, "The file arrived damaged. It will be sent again.")
                            if (!s.files.file(company, id).isFile) s.files.save(company, id) { temp.copyTo(it, overwrite = true) }
                        }
                    } finally { temp.delete() }
                    call.ok()
                }
                put("/inbox") {
                    val u = user(call); val company = call.company
                    val name = File(call.request.queryParameters["name"].orEmpty()).name.take(200)
                    val seat = io { s.db.tx { c -> s.auth.seat(c, u, company) } }
                    if (!seat.access.own(Area.Purchasing)) throw Refused(403, "You don't have permission to hand in receipts.")
                    if (!Inbox.isReceipt(File(name))) throw Refused(415, "Only PDF and picture files can be read.")
                    val temp = io { File.createTempFile("inbox", null) }
                    try {
                        temp.outputStream().use { out -> call.copy(Inbox.MAX) { b, n -> out.write(b, 0, n) } }
                        if (!io { s.inbox.add(company, temp, name, seat.memberId, "web", seat.session) }) throw Refused(409, "This receipt was added before.")
                    } finally { temp.delete() }
                    call.ok()
                }
            }
        }
    }
}

private fun page(name: String): ByteArray = com.bookwatch.desk.Pages.read(name)

private suspend fun passOn(call: ApplicationCall, s: Server) {
    val user = withContext(Dispatchers.IO) { s.auth.user(call.token()) }
    val remote = withContext(Dispatchers.IO) { s.remotes.find(user, call.company) } ?: return
    val method = call.request.httpMethod.value
    val body = if (method == "GET") null else withContext(Dispatchers.IO) { File.createTempFile("pass", null) }
    try {
        body?.outputStream()?.use { out -> call.copy(Inbox.MAX) { b, n -> out.write(b, 0, n) } }
        withContext(Dispatchers.IO) {
            val r = s.remotes.forward(remote, method, call.request.uri, call.request.header(HttpHeaders.ContentType), body)
            r.body().use { input ->
                call.response.header("X-Content-Type-Options", "nosniff")
                call.respondOutputStream(if (r.headers().firstValue("Content-Type").orElse("").startsWith("application/json")) ContentType.Application.Json else ContentType.Application.OctetStream, HttpStatusCode.fromValue(r.statusCode())) { input.copyTo(this) }
            }
        }
    } finally { body?.delete() }
}
