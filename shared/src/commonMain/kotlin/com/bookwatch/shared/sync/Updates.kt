package com.bookwatch.shared.sync

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One version and what changed in it. [page] and [apk] are only known for releases read from GitHub. */
@Serializable
data class Release(val version: String, val notes: List<String>, val page: String? = null, val apk: String? = null)

/**
 * What the server tells its web page: [versions] it knows from its own changelog, and [newer] ones that are out.
 * [checks] is whether it may ask GitHub at all, [auto] whether it does so by itself once a day.
 */
@Serializable
data class UpdateInfo(val version: String, val versions: List<Release>, val newer: List<Release>, val checks: Boolean, val auto: Boolean, val problem: String?)

@Serializable
data class UpdateChoice(val auto: Boolean)

/** New versions and what changed in earlier ones. Asking GitHub sends nothing about the person or their books. */
object Updates {
    /** CHANGELOG.md, which the build puts into the app and the server. */
    const val CHANGELOG = "/bookwatch/CHANGELOG.md"
    private const val RELEASES = "https://api.github.com/repos/TimBuildIt/bookwatch/releases?per_page=30"

    fun changelog(text: String): List<Release> = text.split(Regex("(?m)^## ")).drop(1).map { block ->
        Release(block.lineSequence().first().trim(), notes(block.substringAfter('\n', "")))
    }

    /** The published releases, newest first. */
    suspend fun published(http: HttpClient): List<Release> {
        val answer = http.get(RELEASES) { header("Accept", "application/vnd.github+json"); header("User-Agent", "BookWatch") }
        if (answer.status.value != 200) throw ServerException(answer.status.value, "GitHub answered ${answer.status.value}.")
        return releases(answer.bodyAsText())
    }

    fun releases(json: String): List<Release> = Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }.filter { !it.yes("draft") && !it.yes("prerelease") }.map { r ->
        val apk = r["assets"]?.jsonArray?.map { it.jsonObject }?.firstOrNull { it.text("name").endsWith(".apk") }?.text("browser_download_url")
        Release(r.text("tag_name").removePrefix("v"), notes(r.text("body")), r.text("html_url"), apk)
    }

    private fun JsonObject.text(k: String) = this[k]?.jsonPrimitive?.contentOrNull.orEmpty()
    private fun JsonObject.yes(k: String) = this[k]?.jsonPrimitive?.booleanOrNull == true
    private fun notes(text: String) = text.lines().map { it.trim().replace(Regex("^[-*] "), "").replace("`", "") }.filter { it.isNotEmpty() && !it.startsWith("#") }

    fun newer(all: List<Release>, than: String) = all.filter { isNewer(it.version, than) }

    /** Whether [version] ("0.11.0") comes after [than]. A release candidate comes before its release. */
    fun isNewer(version: String, than: String): Boolean {
        fun main(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        fun candidate(v: String) = v.substringAfter('-', "").takeIf { it.isNotEmpty() }?.let { Regex("\\d+").find(it)?.value?.toInt() ?: 0 } ?: Int.MAX_VALUE
        val a = main(version); val b = main(than)
        for (i in 0 until maxOf(a.size, b.size)) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x > y }
        return candidate(version) > candidate(than)
    }
}
