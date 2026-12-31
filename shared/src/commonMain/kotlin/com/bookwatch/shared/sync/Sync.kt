package com.bookwatch.shared.sync

import com.bookwatch.shared.domain.Ledger
import com.bookwatch.shared.domain.addMonths
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveLink
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What a phone keeps of one company. The server always keeps everything. */
@Serializable
data class KeepRules(
    /** How many years besides this one; null keeps all of them. */
    val years: Int? = 2,
    val media: Media = Media.Recent,
    val mediaMonths: Int = 1,
    /** Projects kept whole, with their pictures, whatever the other settings say. */
    val projects: List<String> = emptyList(),
    val filesOnWifiOnly: Boolean = true,
) {
    enum class Media(val label: String) { Viewed("Only what I've opened"), Recent("Recent ones"), All("All of them") }

    fun from(today: String): String = years?.let { "${today.take(4).toInt() - it}-01-01" } ?: ""
}

fun Store.keepRules(company: String): KeepRules =
    meta("keep:$company")?.let { runCatching { ApiJson.decodeFromString(KeepRules.serializer(), it) }.getOrNull() } ?: KeepRules()

fun Store.saveKeepRules(company: String, rules: KeepRules) = tx {
    val before = keepRules(company)
    setMeta("keep:$company", ApiJson.encodeToString(KeepRules.serializer(), rules))
    // Keeping more than before: fetch what isn't here yet.
    if (rules.from(todayIso()) < before.from(todayIso()) || !before.projects.containsAll(rules.projects)) rewind(company)
    poke()
}

class ServerException(val status: Int, message: String) : Exception(message)

/** Talks to one server with one login. */
class Api(private val http: HttpClient, val server: String, private val token: String) {
    private suspend fun call(method: HttpMethod, path: String, body: HttpRequestBuilder.() -> Unit = {}): HttpResponse {
        val r = http.request {
            this.method = method
            url(server.trimEnd('/') + API + path)
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            body()
        }
        if (!r.status.isSuccess()) {
            val text = r.bodyAsText()
            throw ServerException(r.status.value, runCatching { ApiJson.decodeFromString(ApiError.serializer(), text).error }.getOrDefault("The server answered ${r.status.value}."))
        }
        return r
    }

    suspend fun <A, B> post(path: String, a: KSerializer<A>, value: A, b: KSerializer<B>): B =
        ApiJson.decodeFromString(b, call(HttpMethod.Post, path) { contentType(ContentType.Application.Json); setBody(ApiJson.encodeToString(a, value)) }.bodyAsText())

    suspend fun <B> get(path: String, b: KSerializer<B>): B = ApiJson.decodeFromString(b, call(HttpMethod.Get, path).bodyAsText())
    suspend fun upload(path: String, bytes: ByteArray) { call(HttpMethod.Put, path) { setBody(bytes) } }
    suspend fun download(path: String): ByteArray = call(HttpMethod.Get, path).readRawBytes()
    suspend fun delete(path: String) { call(HttpMethod.Delete, path) }
}

/** Where a device keeps the files themselves. */
interface FileVault {
    suspend fun read(id: String): ByteArray?
    suspend fun write(id: String, bytes: ByteArray)
    suspend fun remove(id: String)
}

/**
 * Brings one company on this device and its server together: sends what changed here, fetches what changed there, then
 * lets go of what the settings say this phone needn't keep. It can stop anywhere and be run again; nothing is marked
 * sent until the server has confirmed it, and the server ignores a change it already has.
 */
class Sync(
    private val store: Store,
    private val http: HttpClient,
    private val device: String,
    private val token: (connectionId: String) -> String?,
    private val files: FileVault,
    /** Which browser the web page's copy is working for. */
    private val session: () -> String = { "" },
) {
    fun api(c: Connection): Api = Api(http, c.url, token(c.id) ?: throw ServerException(401, "Sign in to ${c.url} again."))

    /** What was changed in a company and by whom, from its server. Null for a company that only lives on this device. */
    suspend fun history(company: String, before: Long, session: String = ""): HistoryResponse? {
        val c = store.connections().firstOrNull { it.id == store.link(company)?.connectionId } ?: return null
        return api(c).post("/companies/$company/history", HistoryRequest.serializer(), HistoryRequest(before, session = session), HistoryResponse.serializer())
    }

    /** Who is signed in on a server and who was: everyone for its owner, otherwise only this person's own. */
    suspend fun signIns(c: Connection): List<SignIn> = known { api(c).get("/sessions", SignIns.serializer()).list }
    suspend fun endSignIns(c: Connection, ids: List<String>): List<SignIn> = known { api(c).post("/sessions/end", EndSignIns.serializer(), EndSignIns(ids), SignIns.serializer()).list }
    private inline fun <T> known(ask: () -> T): T = try { ask() } catch (e: ServerException) { throw if (e.status == 404) ServerException(404, "This server is too old for this. Update it first.") else e }

    /** [heavy] allows sending and fetching pictures (false on mobile data when set to Wi-Fi only). */
    suspend fun run(company: String, heavy: Boolean) {
        val link = store.link(company) ?: return
        val connection = store.connections().firstOrNull { it.id == link.connectionId } ?: return
        try {
            val api = api(connection)
            var tries = 0
            while (!push(api, company) || !pull(api, company)) {
                if (++tries > 2) throw ServerException(409, "The server seems to have been put back to a backup, but comparing with it failed.")
                recover(api, company)
            }
            if (heavy || !store.keepRules(company).filesOnWifiOnly) syncFiles(api, company)
            store.link(company)?.let { store.saveLink(it.copy(lastSync = Clock.System.now().toEpochMilliseconds(), problem = "")) }
        } catch (e: ServerException) {
            // Something a person has to look at; being offline isn't, so other exceptions just pass through.
            store.link(company)?.let { store.saveLink(it.copy(problem = e.message ?: "The server refused.")) }
            throw e
        }
    }

    /** False when the server was put back to a backup and has to be compared with first. */
    private suspend fun push(api: Api, company: String): Boolean {
        while (true) {
            val batch = store.dirty(company, 200)
            if (batch.isEmpty()) return true
            val rows = batch.map { d ->
                val values = if (d.columns == null) d.row.values else d.row.values.filterKeys { it in d.columns }
                PushRow(d.table.name, d.row.id, d.mutation, d.version, d.row.updatedAt, toJson(d.table, values - "updated_at"))
            }
            val since = store.link(company)?.cursor ?: 0
            val answer = api.post("/companies/$company/push", PushRequest.serializer(), PushRequest(device, rows, since, store.meta("mark:$company").orEmpty().takeIf { since > 0 }.orEmpty(), session()), PushResponse.serializer())
            if (answer.restored) return false
            val results = answer.results
            store.tx {
                results.forEach { r ->
                    if (Tables.byName(r.table) == null) return@forEach
                    if (r.refused != null) store.refuse(r.table, r.id, r.mutation, r.refused) else store.acknowledge(r.table, r.id, r.mutation, r.version)
                }
            }
            if (results.size < batch.size) throw ServerException(500, "The server didn't answer for every change; they'll be sent again.")
        }
    }

    private suspend fun pull(api: Api, company: String): Boolean {
        var rounds = 0
        while (true) {
            val link = store.link(company) ?: return true
            val rules = store.keepRules(company)
            val from = rules.from(todayIso())
            // Started over, or the cut-off moved back: what was thinned out before has to be compared again.
            val oldHash = if (link.cursor == 0L || from != link.keepFrom) "" else store.meta("old:$company").orEmpty()
            val since = if (link.keepFrom.isNotEmpty() && from < link.keepFrom) 0 else link.cursor
            val r = api.post(
                "/companies/$company/pull", PullRequest.serializer(),
                PullRequest(since, from, TimeZone.currentSystemDefault().id, rules.projects, 1000, oldHash, if (since > 0) store.meta("mark:$company").orEmpty() else ""), PullResponse.serializer(),
            )
            if (r.restored) return false
            if (link.access.isNotEmpty() && (r.access != link.access || r.memberId != link.memberId)) {
                // Different permissions mean different rows and columns: start from a clean slate.
                store.tx {
                    Tables.all.forEach { store.forget(company, it.name, "_version > 0", emptyList()) }
                    store.saveLink(link.copy(access = r.access, memberId = r.memberId, cursor = 0))
                    store.setMeta("old:$company", "")
                }
                if (++rounds > 3) throw ServerException(409, "Permissions keep changing; try again later.")
                continue
            }
            store.tx {
                apply(company, r.rows)
                // Keep a mirror setting or problem saved meanwhile.
                val now = store.link(company) ?: return@tx
                store.saveLink(now.copy(cursor = r.next, access = r.access, memberId = r.memberId, keepFrom = from))
                store.setMeta("mark:$company", r.mark)
            }
            if (r.more) continue
            tidy(api, company, from, r)
            return true
        }
    }

    /**
     * The server was put back to a backup, so it lacks the latest changes and counts from an earlier number. Everything
     * here is compared with it: what it lacks is queued again, as far as this person may change it, and then all of it is
     * fetched anew.
     */
    private suspend fun recover(api: Api, company: String) {
        val access = store.link(company)?.accessRules() ?: return
        fun parent(table: String, id: String) = Tables.byName(table)?.let { store.get(it, id)?.values }
        Tables.all.forEach { t ->
            store.rows("SELECT id FROM \"${t.name}\" WHERE company_id = ? AND _version > 0", listOf(company), listOf(ColType.Text)).map { it[0] as String }.chunked(500).forEach { ids ->
                val there = api.post("/companies/$company/rows", RowsRequest.serializer(), RowsRequest(mapOf(t.name to ids)), RowsResponse.serializer()).rows.associateBy { it.id }
                store.tx {
                    ids.forEach { id ->
                        val mine = store.get(t, id) ?: return@forEach
                        val theirs = there[id]
                        val their = theirs?.values?.get("updated_at")?.jsonPrimitive?.longOrNull
                        val may = access.refusal(t.name, null, mine.values, ::parent) == null
                        // Its files may be older too. It ignores the ones it has.
                        if (may && t.name == "attachment") store.exec("UPDATE _file SET uploaded = 0 WHERE id = ? AND here = 1", listOf(id))
                        when {
                            theirs != null && (their == null || their >= mine.updatedAt) -> store.based(t.name, id, theirs.version)
                            may -> store.sendAgain(t.name, id, theirs?.version ?: 0)
                        }
                    }
                }
            }
        }
        store.tx {
            store.rewind(company)
            store.setMeta("mark:$company", "")
            store.setMeta("old:$company", "")
        }
    }

    private fun apply(company: String, rows: List<PullRow>) = rows.forEach { row ->
        val t = Tables.byName(row.table) ?: return@forEach
        store.receive(t, company, row.id, fromJson(t, row.values), row.version)
    }

    /** Drops what is older than the cut-off, except what the server says is still active, and takes over its totals. */
    private suspend fun tidy(api: Api, company: String, from: String, r: PullResponse) {
        val old = r.old
        if (from.isNotEmpty() && old != null) {
            val missing = old.mapValues { (table, ids) -> ids.filter { id -> store.number("SELECT COUNT(*) FROM \"$table\" WHERE id = ?", id) == 0L } }.filterValues { it.isNotEmpty() }
            missing.flatMap { (t, ids) -> ids.map { t to it } }.chunked(500).forEach { part ->
                val got = api.post("/companies/$company/rows", RowsRequest.serializer(), RowsRequest(part.groupBy({ it.first }, { it.second })), RowsResponse.serializer())
                store.tx { apply(company, got.rows) }
            }
        }
        store.tx {
            // Something changed here since it was sent: thin out next time, or the totals could miss it.
            if (Ledger.PRUNED.any { store.number("SELECT COUNT(*) FROM \"$it\" WHERE company_id = ? AND _dirty != ''", company) > 0 }) {
                store.setMeta("old:$company", "")
                return@tx
            }
            if (from.isNotEmpty() && old != null) {
                val millis = LocalDate.parse(from).atStartOfDayIn(TimeZone.currentSystemDefault()).toEpochMilliseconds()
                Ledger.PRUNED.forEach { table ->
                    val stay = old[table].orEmpty().toSet()
                    val aged = Ledger.aged(table, company, from, millis)
                    goneFrom[table] = store.rows(aged, emptyList(), listOf(ColType.Text)).map { it[0] as String }.filter { it !in stay }
                }
                goneFrom.forEach { (table, ids) -> ids.chunked(500).forEach { part -> store.forget(company, table, "id IN (${part.joinToString { "?" }})", part) } }
                goneFrom.clear()
            }
            store.exec("DELETE FROM _carry WHERE company_id = ?", listOf(company))
            r.carry.forEach { store.exec("INSERT INTO _carry (company_id, kind, key, amount) VALUES (?, ?, ?, ?)", listOf(company, it.kind, it.key, it.amount)) }
            store.setMeta("old:$company", r.oldHash)
        }
    }

    // Collected first and removed after, because finding a line's age needs its document.
    private val goneFrom = LinkedHashMap<String, List<String>>()

    // ---- Pictures and other files

    private suspend fun syncFiles(api: Api, company: String) {
        val waiting = store.rows(
            "SELECT f.id FROM _file f JOIN attachment a ON a.id = f.id WHERE f.company_id = ? AND f.here = 1 AND f.uploaded = 0 AND a._version > 0 AND a.deleted_at IS NULL",
            listOf(company), listOf(ColType.Text),
        ).map { it[0] as String }
        waiting.forEach { id ->
            val bytes = files.read(id) ?: return@forEach
            api.upload("/companies/$company/files/$id", bytes)
            store.exec("UPDATE _file SET uploaded = 1 WHERE id = ?", listOf(id))
        }
        val rules = store.keepRules(company)
        val since = addMonths(todayIso(), -rules.mediaMonths)
        val projects = rules.projects.toSet()
        store.of(Tables.attachment, listOf(company)).forEach { a ->
            val state = store.rows("SELECT here, uploaded, viewed_at FROM _file WHERE id = ?", listOf(a.id), listOf(ColType.Number, ColType.Number, ColType.Number)).firstOrNull()
            val here = state?.get(0) == 1L
            val keep = a.projectId in projects || a.ownerTable == "company" || isActive(a.ownerTable, a.ownerId) || when (rules.media) {
                KeepRules.Media.All -> true
                KeepRules.Media.Recent -> a.date >= since
                KeepRules.Media.Viewed -> false
            }
            if (keep && !here) runCatching { fetch(api, company, a.id) }.onFailure { if (it !is ServerException) throw it }
            // Opened ones stay a month after they were last looked at. A file is only removed once the server has it.
            val recentlyViewed = (state?.get(2) as Long? ?: 0) > Clock.System.now().toEpochMilliseconds() - 30L * 86_400_000
            if (!keep && here && state?.get(1) == 1L && !recentlyViewed) {
                files.remove(a.id)
                store.exec("UPDATE _file SET here = 0 WHERE id = ?", listOf(a.id))
            }
        }
        // Files of deleted records.
        store.rows("SELECT f.id FROM _file f JOIN attachment a ON a.id = f.id WHERE f.company_id = ? AND f.here = 1 AND a.deleted_at IS NOT NULL AND a._dirty = ''", listOf(company), listOf(ColType.Text)).forEach {
            files.remove(it[0] as String)
            store.exec("DELETE FROM _file WHERE id = ?", listOf(it[0]))
        }
        store.poke("attachment")
    }

    private fun isActive(table: String, id: String): Boolean = when (table) {
        "document" -> store.get(Tables.document, id)?.let { it.status !in com.bookwatch.shared.access.Access.FINAL } ?: false
        "receipt" -> store.get(Tables.receipt, id)?.status == "review"
        else -> false
    }

    private suspend fun fetch(api: Api, company: String, id: String) {
        files.write(id, api.download("/companies/$company/files/$id"))
        store.exec("INSERT OR REPLACE INTO _file (id, company_id, here, uploaded, viewed_at) VALUES (?, ?, 1, 1, COALESCE((SELECT viewed_at FROM _file WHERE id = ?), 0))", listOf(id, company, id))
    }

    /** The file, fetched now if it isn't on this device. Null when it can't be had at the moment. */
    suspend fun open(company: String, id: String): ByteArray? {
        val bytes = files.read(id) ?: runCatching {
            val c = store.connections().first { it.id == store.link(company)?.connectionId }
            fetch(api(c), company, id)
            files.read(id)
        }.getOrNull()
        if (bytes != null) store.exec("UPDATE _file SET viewed_at = ? WHERE id = ?", listOf(Clock.System.now().toEpochMilliseconds(), id))
        return bytes
    }
}

/** Remembers a file made on this device so it gets sent. */
suspend fun Store.addFile(files: FileVault, company: String, id: String, bytes: ByteArray) {
    files.write(id, bytes)
    exec("INSERT OR REPLACE INTO _file (id, company_id, here, uploaded, viewed_at) VALUES (?, ?, 1, 0, ?)", listOf(id, company, Clock.System.now().toEpochMilliseconds()))
    poke("attachment")
}

/** Whether a link still has anything on this device that its server doesn't have. */
fun Store.unsent(l: Link): Long =
    if (l.connectionId == null) 0 else dirtyCount(l.companyId) + number("SELECT COUNT(*) FROM _file WHERE company_id = ? AND here = 1 AND uploaded = 0", l.companyId)
