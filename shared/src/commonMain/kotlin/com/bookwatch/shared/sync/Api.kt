package com.bookwatch.shared.sync

import com.bookwatch.shared.schema.ColType
import com.bookwatch.shared.schema.TableDef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What the app and the server say to each other. Documented in docs/API.md. New fields need a default, so old and new versions keep working together. */
const val API = "/api/v1"

val ApiJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

@Serializable data class Health(val name: String = "bookwatch", val version: String, val setupNeeded: Boolean)
@Serializable data class SetupRequest(val code: String, val username: String, val password: String, val name: String)
@Serializable data class LoginRequest(val username: String, val password: String, val device: String, val deviceName: String = "")
@Serializable data class JoinRequest(val code: String, val username: String, val password: String, val name: String, val device: String, val deviceName: String = "")
@Serializable data class AcceptRequest(val code: String)
/** [via] is the address of the other server a company lives on, when this one only passes it through. */
@Serializable data class CompanyAccess(val companyId: String, val name: String, val memberId: String, val access: String, val via: String = "")
@Serializable data class LinkRequest(val url: String, val username: String, val password: String, val code: String = "", val name: String = "")
@Serializable data class Session(val token: String = "", val userId: String, val username: String, val name: String, val admin: Boolean = false, val companies: List<CompanyAccess> = emptyList())
@Serializable data class NewCompany(val id: String, val memberId: String, val name: String)
@Serializable data class InviteRequest(val name: String, val access: String, val payCents: Long = 0)
@Serializable data class Invite(val code: String, val name: String, val access: String, val expiresAt: Long)
@Serializable data class PasswordChange(val current: String, val new: String)
/** One sign-in on a server: a phone, a computer or a browser. [ended] is 0 while it works, [how] says why it doesn't any more. */
@Serializable data class SignIn(
    val id: String, val userId: String, val person: String, val username: String, val device: String, val web: Boolean = false, val address: String = "",
    val since: Long, val used: Long, val ended: Long = 0, val how: String = "", val current: Boolean = false,
)
@Serializable data class SignIns(val list: List<SignIn>)
@Serializable data class EndSignIns(val ids: List<String>)
@Serializable data class ApiError(val error: String)

/**
 * [PushRequest.mark] and [PullRequest.mark] name the change a device has got to ("since"). When the server knows another
 * change by that number, or none, it was restored from a backup; it then does nothing and answers "restored".
 */
/** [PushRequest.session] is the browser a change was made in; only the web page's own copy on the server says it. */
/** One changed row: only the columns that changed. [base] is the version the change was made on top of. */
@Serializable data class PushRow(val table: String, val id: String, val mutation: String, val base: Long, val at: Long, val values: JsonObject)
@Serializable data class PushRequest(val device: String, val rows: List<PushRow>, val since: Long = 0, val mark: String = "", val session: String = "")
@Serializable data class PushResult(val table: String, val id: String, val mutation: String, val version: Long = 0, val refused: String? = null)
@Serializable data class PushResponse(val results: List<PushResult> = emptyList(), val restored: Boolean = false)

/** [from] (a date) and [projects] say what this phone keeps; empty means everything. */
@Serializable data class PullRequest(val since: Long, val from: String = "", val zone: String = "UTC", val projects: List<String> = emptyList(), val limit: Int = 1000, val oldHash: String = "", val mark: String = "")
@Serializable data class PullRow(val table: String, val id: String, val version: Long, val values: JsonObject)
@Serializable data class Carry(val kind: String, val key: String, val amount: Long)

/**
 * The last page ([more] false) also says how to tidy up: [old] lists the rows from before the cut-off that are kept
 * because they're still active, everything older can go, and [carry] is what the rows that went add up to.
 */
@Serializable data class PullResponse(
    val rows: List<PullRow>, val next: Long, val more: Boolean, val access: String, val memberId: String,
    val old: Map<String, List<String>>? = null, val oldHash: String = "", val carry: List<Carry> = emptyList(),
    val mark: String = "", val restored: Boolean = false,
)
@Serializable data class RowsRequest(val ids: Map<String, List<String>>)
@Serializable data class RowsResponse(val rows: List<PullRow>)

fun toJson(t: TableDef<*>, values: Map<String, Any?>): JsonObject = JsonObject(
    values.filterKeys { it != "id" && it != "company_id" && t.column(it) != null }.mapValues { (_, v) ->
        when (v) { null -> JsonNull; is Long -> JsonPrimitive(v); else -> JsonPrimitive(v as String) }
    },
)

/** Unknown columns (from a newer version) are left out; a value of the wrong kind is an error. */
fun fromJson(t: TableDef<*>, json: JsonObject): Map<String, Any?> = buildMap {
    json.forEach { (name, v) ->
        val c = t.column(name) ?: return@forEach
        if (name == "id" || name == "company_id") return@forEach
        val p = v as? JsonPrimitive ?: throw IllegalArgumentException("$name isn't a value")
        put(name, if (p is JsonNull) (if (c.nullable) null else c.default) else if (c.type == ColType.Number) p.longOrNull ?: throw IllegalArgumentException("$name isn't a whole number") else p.content)
    }
}
