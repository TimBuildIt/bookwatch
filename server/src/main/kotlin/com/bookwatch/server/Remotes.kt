package com.bookwatch.server

import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.sync.API
import com.bookwatch.shared.sync.ApiError
import com.bookwatch.shared.sync.ApiJson
import com.bookwatch.shared.sync.JoinRequest
import com.bookwatch.shared.sync.LinkRequest
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.Session
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Lets someone see a company on another server through their login here. This server signs in there as that person and
 * passes their requests on, so the other server still decides what they may see. Their phone and the web pages need
 * nothing special: the company simply appears in their list.
 */
class Remotes(private val db: Db, data: File) {
    private val random = SecureRandom()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).followRedirects(HttpClient.Redirect.NEVER).build()

    /** Kept next to the files, not in the database, so a copy of the database alone can't open other servers. */
    private val key: SecretKeySpec by lazy {
        val f = File(data, "secret.key")
        if (!f.isFile) {
            data.mkdirs()
            f.writeText(Base64.getEncoder().encodeToString(ByteArray(32).also(random::nextBytes)))
            runCatching { java.nio.file.Files.setPosixFilePermissions(f.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")) }
        }
        SecretKeySpec(Base64.getDecoder().decode(f.readText().trim()), "AES")
    }

    private fun seal(text: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + c.doFinal(text.toByteArray()))
    }

    private fun open(sealed: String): String {
        val b = Base64.getDecoder().decode(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    class Remote(val url: String, val token: String)

    fun find(user: User, company: String): Remote? {
        val row = db.tx { c ->
            // A company that lives here is never fetched from elsewhere.
            if (c.query("SELECT 1 FROM _books WHERE company_id = ?", company) { true }.isNotEmpty()) null
            else c.query("SELECT url, token FROM _remote WHERE user_id = ? AND company_id = ?", user.id, company) { it.getString(1) to it.getString(2) }.firstOrNull()
        } ?: return null
        return Remote(row.first, runCatching { open(row.second) }.getOrElse { throw Refused(403, "Link ${row.first} again: this server's key has changed.") })
    }

    /** Signs in on the other server (or uses an invite there) and remembers the companies it offers. */
    fun link(user: User, q: LinkRequest): Int {
        // This makes the server call an address someone typed in, so it is only for whoever runs the server.
        if (!user.admin) throw Refused(403, "Only the server's owner can link other servers. Connect to that server in the app instead.")
        val url = clean(q.url)
        val device = "via-${newId()}"
        val body = if (q.code.isBlank()) "/login" to ApiJson.encodeToString(LoginRequest.serializer(), LoginRequest(q.username, q.password, device, "Through my own server"))
        else "/join" to ApiJson.encodeToString(JoinRequest.serializer(), JoinRequest(q.code, q.username, q.password, q.name.ifBlank { user.name }, device, "Through my own server"))
        val r = send(url, HttpRequest.newBuilder(URI(url + API + body.first)).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.second)))
        val text = r.body().use { it.readNBytes(1_000_000).decodeToString() }
        if (r.statusCode() != 200) throw Refused(400, runCatching { ApiJson.decodeFromString(ApiError.serializer(), text).error }.getOrDefault("$url doesn't answer like a BookWatch server."))
        val session = runCatching { ApiJson.decodeFromString(Session.serializer(), text) }.getOrElse { throw Refused(400, "$url doesn't answer like a BookWatch server.") }
        // Only what lives there, not what it passes through itself: two servers linked to each other must not go in circles.
        val companies = session.companies.filter { it.via.isEmpty() }
        if (companies.isEmpty()) throw Refused(400, "That login has no companies on $url.")
        db.tx { c ->
            companies.forEach {
                c.run(
                    "INSERT INTO _remote (user_id, company_id, url, name, member_id, access, token) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (user_id, company_id) DO UPDATE SET url = EXCLUDED.url, name = EXCLUDED.name, member_id = EXCLUDED.member_id, access = EXCLUDED.access, token = EXCLUDED.token",
                    user.id, it.companyId, url, it.name.take(200), it.memberId, it.access, seal(session.token),
                )
            }
        }
        return companies.size
    }

    fun unlink(user: User, company: String) { db.tx { c -> c.run("DELETE FROM _remote WHERE user_id = ? AND company_id = ?", user.id, company) } }

    /** Passes one request on. The caller must close the answer's body. */
    fun forward(remote: Remote, method: String, path: String, contentType: String?, body: File?): HttpResponse<InputStream> {
        val b = HttpRequest.newBuilder(URI(remote.url + path)).timeout(Duration.ofMinutes(5)).header("Authorization", "Bearer ${remote.token}")
        if (contentType != null) b.header("Content-Type", contentType)
        b.method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofFile(body.toPath()))
        val r = send(remote.url, b)
        if (r.statusCode() == 401) {
            r.body().close()
            // Not a 401 to our own client: its sign-in here is fine.
            throw Refused(403, "The sign-in on ${remote.url} has ended. Link it again.")
        }
        return r
    }

    private fun send(url: String, b: HttpRequest.Builder): HttpResponse<InputStream> =
        try { http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream()) } catch (e: java.io.IOException) { throw Refused(502, "$url can't be reached right now.") }

    private fun clean(text: String): String {
        val u = runCatching { URI(text.trim().let { if ("://" in it) it else "https://$it" }) }.getOrNull()
        if (u == null || u.scheme !in listOf("http", "https") || u.host.isNullOrEmpty() || u.userInfo != null || u.query != null) throw Refused(400, "That isn't a server address.")
        return u.toString().trimEnd('/')
    }
}
