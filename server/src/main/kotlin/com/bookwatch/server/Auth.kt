package com.bookwatch.server

import com.bookwatch.shared.access.Access
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.sync.CompanyAccess
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SignIn
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

typealias Refused = com.bookwatch.desk.Refused

/** [session] is this sign-in; the web page's own copy of the books has none. */
class User(val id: String, val username: String, val name: String, val admin: Boolean, val device: String, val session: String? = null)

/** Where someone signs in from. */
class Origin(val agent: String = "", val address: String = "")

/** Someone's place in one company: who they are there and what they may do. */
class Seat(val companyId: String, val memberId: String, val access: Access, val device: String, val session: String? = null)

class Auth(private val db: Db, setupCode: String?) {
    private val random = SecureRandom()

    /** Needed once, to create the first login. Shown in the container's log, so only the server's owner can use it. */
    val setupCode: String = setupCode?.takeIf { it.isNotBlank() } ?: code(8)

    fun setupNeeded(): Boolean = db.tx { c -> c.query("SELECT 1 FROM _user LIMIT 1") { true }.isEmpty() }

    fun setup(code: String, username: String, password: String, name: String, device: String, from: Origin = Origin()): Session {
        limit("setup")
        if (!same(code.trim(), setupCode)) { failed("setup"); throw Refused(403, "That setup code isn't right. It's in the server's log.") }
        return db.tx { c ->
            c.query("SELECT pg_advisory_xact_lock(7264002)") { }
            if (c.query("SELECT 1 FROM _user LIMIT 1") { true }.isNotEmpty()) throw Refused(409, "This server is already set up. Sign in instead.")
            val id = createUser(c, username, password, name, admin = true)
            session(c, id, device, "", from)
        }
    }

    fun login(username: String, password: String, device: String, deviceName: String, from: Origin = Origin()): Session {
        val u = username.trim().lowercase()
        limit(u)
        val row = db.tx { c -> c.query("SELECT id, password FROM _user WHERE username = ?", u) { it.getString(1) to it.getString(2) }.firstOrNull() }
        // An unknown name takes as long as a wrong password, so names can't be guessed.
        val ok = verify(password, row?.second ?: DUMMY)
        if (row == null || !ok) { failed(u); throw Refused(401, "Wrong name or password.") }
        failures.remove(u)
        return db.tx { c -> session(c, row.first, device, deviceName, from) }
    }

    /** Uses an invite, making a login first or using the one this person already has on this server. */
    fun join(code: String, username: String, password: String, name: String, device: String, deviceName: String, from: Origin = Origin()): Session {
        limit("invite")
        val u = username.trim().lowercase()
        val invited = db.tx { c -> c.query("SELECT 1 FROM _invite WHERE hash = ? AND used_by IS NULL AND expires_at > ?", sha(clean(code)), now()) { true }.isNotEmpty() }
        if (!invited) { failed("invite"); throw Refused(404, "That invite code isn't valid any more. Ask for a new one.") }
        val exists = db.tx { c -> c.query("SELECT 1 FROM _user WHERE username = ?", u) { true }.isNotEmpty() }
        if (exists) {
            val s = login(username, password, device, deviceName, from)
            accept(s.userId, code)
            return db.tx { c -> describe(c, s.userId).copy(token = s.token) }
        }
        return db.tx { c ->
            val id = createUser(c, username, password, name, admin = false)
            take(c, id, code)
            session(c, id, device, deviceName, from)
        }
    }

    fun accept(userId: String, code: String): Session {
        limit("invite")
        return db.tx { c -> take(c, userId, code); describe(c, userId) }
    }

    private fun take(c: Connection, userId: String, code: String) {
        class Inv(val company: String, val name: String, val access: String, val pay: Long)
        val inv = c.query("SELECT company_id, name, access, pay_cents FROM _invite WHERE hash = ? AND used_by IS NULL AND expires_at > ? FOR UPDATE", sha(clean(code)), now()) {
            Inv(it.getString(1), it.getString(2), it.getString(3), it.getLong(4))
        }.firstOrNull() ?: run { failed("invite"); throw Refused(404, "That invite code isn't valid any more. Ask for a new one.") }
        if (c.query("SELECT 1 FROM member WHERE company_id = ? AND user_id = ? AND active = 1 AND deleted_at IS NULL", inv.company, userId) { true }.isNotEmpty()) throw Refused(409, "You're already in this company.")
        Books.write(c, inv.company, "member", newId(), mapOf("name" to inv.name, "user_id" to userId, "access" to inv.access, "pay_cents" to inv.pay, "active" to 1L), null, "server")
        c.run("UPDATE _invite SET used_by = ? WHERE hash = ?", userId, sha(clean(code)))
    }

    fun invite(seat: Seat, name: String, access: String, pay: Long): Pair<String, Long> {
        val code = code(10)
        val expires = now() + 14L * DAY
        // Through Access and back, so nothing unknown gets stored.
        db.tx { c -> c.run("INSERT INTO _invite (hash, company_id, name, access, pay_cents, expires_at) VALUES (?, ?, ?, ?, ?, ?)", sha(code), seat.companyId, name.take(100), Access.decode(access, null).encode(), pay, expires) }
        return code.chunked(5).joinToString("-") to expires
    }

    fun changePassword(user: User, current: String, new: String) {
        limit(user.username)
        db.tx { c ->
            val stored = c.query("SELECT password FROM _user WHERE id = ?", user.id) { it.getString(1) }.first()
            if (!verify(current, stored)) { failed(user.username); throw Refused(403, "The current password isn't right.") }
            checkPassword(new)
            c.run("UPDATE _user SET password = ? WHERE id = ?", hash(new), user.id)
            // Everyone else holding a login for this person is signed out.
            end(c, c.query("SELECT session FROM _token WHERE user_id = ? AND session IS NOT NULL AND session IS DISTINCT FROM ?", user.id, user.session) { it.getString(1) }, "Password changed")
        }
    }

    private fun createUser(c: Connection, username: String, password: String, name: String, admin: Boolean): String {
        val u = username.trim().lowercase()
        if (!Regex("[a-z0-9._@+-]{2,60}").matches(u)) throw Refused(400, "Use 2 to 60 letters, digits or . _ @ + - for the user name.")
        checkPassword(password)
        if (c.query("SELECT 1 FROM _user WHERE username = ?", u) { true }.isNotEmpty()) throw Refused(409, "That user name is taken.")
        return newId().also { c.run("INSERT INTO _user (id, username, name, password, admin, created_at) VALUES (?, ?, ?, ?, ?, ?)", it, u, name.trim().ifEmpty { u }.take(100), hash(password), admin, now()) }
    }

    private fun checkPassword(p: String) { if (p.length !in 8..200) throw Refused(400, "Use a password of at least 8 characters.") }

    /** Without [from] it is the server's own sign-in for the web page, which nobody has to know about. */
    private fun session(c: Connection, userId: String, device: String, deviceName: String, from: Origin?): Session {
        val token = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        end(c, c.query("SELECT session FROM _token WHERE user_id = ? AND device = ? AND session IS NOT NULL", userId, device.take(100)) { it.getString(1) }, "Signed in again")
        c.run("DELETE FROM _token WHERE user_id = ? AND device = ?", userId, device.take(100))
        val id = from?.let { newId() }
        val name = (from?.takeIf { isWeb(device) }?.let { browser(it.agent) } ?: deviceName).trim().ifEmpty { if (isWeb(device)) "Web browser" else "App" }.take(100)
        if (id != null) c.run("INSERT INTO _session (id, user_id, device, device_name, address, created_at, used_at) VALUES (?, ?, ?, ?, ?, ?, ?)", id, userId, device.take(100), name, from.address.take(60), now(), now())
        c.run("INSERT INTO _token (hash, user_id, device, device_name, created_at, used_at, session) VALUES (?, ?, ?, ?, ?, ?, ?)", sha(token), userId, device.take(100), name, now(), now(), id)
        return describe(c, userId).copy(token = token)
    }

    fun describe(c: Connection, userId: String): Session {
        val companies = c.query(
            "SELECT m.company_id, COALESCE(co.name, ''), m.id, m.access FROM member m LEFT JOIN company co ON co.company_id = m.company_id AND co.id = m.company_id WHERE m.user_id = ? AND m.active = 1 AND m.deleted_at IS NULL ORDER BY 2", userId,
        ) { CompanyAccess(it.getString(1), it.getString(2), it.getString(3), it.getString(4)) }
        val here = companies.map { it.companyId }.toSet()
        val elsewhere = c.query("SELECT company_id, name, member_id, access, url FROM _remote WHERE user_id = ? ORDER BY name", userId) {
            CompanyAccess(it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5))
        }.filter { it.companyId !in here }
        return c.query("SELECT username, name, admin FROM _user WHERE id = ?", userId) { Session("", userId, it.getString(1), it.getString(2), it.getBoolean(3), companies + elsewhere) }.first()
    }

    fun user(token: String?, from: Origin = Origin()): User {
        if (token.isNullOrBlank()) throw Refused(401, "Sign in first.")
        return db.tx { c ->
            val h = sha(token)
            val (user, used) = c.query("SELECT u.id, u.username, u.name, u.admin, t.device, t.used_at, t.session FROM _token t JOIN _user u ON u.id = t.user_id WHERE t.hash = ? AND t.used_at > ?", h, now() - UNUSED) {
                User(it.getString(1), it.getString(2), it.getString(3), it.getBoolean(4), it.getString(5), it.getString(7)) to it.getLong(6)
            }.firstOrNull() ?: throw Refused(401, "Your sign-in has ended. Sign in again.")
            if (now() - used > 5 * 60_000) {
                c.run("UPDATE _token SET used_at = ? WHERE hash = ?", now(), h)
                c.run("UPDATE _session SET used_at = ?, address = COALESCE(NULLIF(?, ''), address) WHERE id = ?", now(), from.address.take(60), user.session)
            }
            user
        }
    }

    /** A sign-in for the web pages' own copy of this person's data. */
    fun deskToken(userId: String): String = db.tx { c -> session(c, userId, "desk-$userId", "Web", null).token }

    fun logout(token: String) = db.tx { c ->
        end(c, c.query("SELECT session FROM _token WHERE hash = ? AND session IS NOT NULL", sha(token)) { it.getString(1) }, "Signed out")
        c.run("DELETE FROM _token WHERE hash = ?", sha(token))
    }

    // ---- Who is signed in

    /** The owner of the server sees everyone's sign-ins, others their own. The ones that work come first. */
    fun signIns(user: User): List<SignIn> = db.tx { c ->
        c.query(
            "SELECT s.id, s.user_id, u.name, u.username, s.device_name, s.device, s.address, s.created_at, s.used_at, s.ended_at, s.ended FROM _session s JOIN _user u ON u.id = s.user_id " +
                "WHERE (? = 1 OR s.user_id = ?) ORDER BY s.ended_at IS NOT NULL, s.used_at DESC LIMIT 2000", if (user.admin) 1L else 0L, user.id,
        ) {
            val used = it.getLong(9); val at = it.getLong(10); val gone = at == 0L && now() - used >= UNUSED
            SignIn(
                it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), isWeb(it.getString(6)), it.getString(7), it.getLong(8), used,
                if (gone) used + UNUSED else at, if (gone) "Not used for a year" else it.getString(11), it.getString(1) == user.session,
            )
        }
    }

    /** Ends sign-ins: those devices have to sign in again before they can do anything here. */
    fun endSignIns(user: User, ids: List<String>) = db.tx { c ->
        val mine = ids.distinct().filter { id -> c.query("SELECT user_id FROM _session WHERE id = ?", id) { it.getString(1) }.firstOrNull()?.let { user.admin || it == user.id } == true }
        if (mine.size != ids.distinct().size) throw Refused(404, "There is no such sign-in.")
        end(c, mine, "Ended by ${user.name}")
    }

    private fun end(c: Connection, sessions: List<String>, how: String) = sessions.forEach {
        c.run("UPDATE _session SET ended_at = ?, ended = ? WHERE id = ? AND ended_at IS NULL", now(), how, it)
        c.run("DELETE FROM _token WHERE session = ?", it)
    }


    /** The one way into a company's data: an active member row for this user in that company. */
    fun seat(c: Connection, user: User, company: String): Seat = c.query(
        "SELECT id, access FROM member WHERE company_id = ? AND user_id = ? AND active = 1 AND deleted_at IS NULL", company, user.id,
    ) { Seat(company, it.getString(1), Access.decode(it.getString(2), it.getString(1)), user.device, user.session) }.firstOrNull() ?: throw Refused(403, "You don't have access to this company.")

    // ---- Slowing down guessing

    private class Failures(var count: Int, var since: Long)
    private val failures = ConcurrentHashMap<String, Failures>()

    private fun limit(key: String) {
        val f = failures[key] ?: return
        if (now() - f.since > 15 * 60_000) { failures.remove(key); return }
        if (f.count >= 10) throw Refused(429, "Too many wrong tries. Wait 15 minutes.")
    }

    private fun failed(key: String) {
        if (failures.size > 10_000) failures.entries.removeIf { now() - it.value.since > 15 * 60_000 }
        failures.compute(key) { _, f -> (f ?: Failures(0, now())).also { it.count++ } }
    }

    /** Without letters and digits that look alike. */
    private fun code(length: Int) = String(CharArray(length) { "ABCDEFGHJKMNPQRSTUVWXYZ23456789".let { a -> a[random.nextInt(a.length)] } })
    private fun clean(code: String) = code.uppercase().filter { it.isLetterOrDigit() }

    private fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        return "$ROUNDS:${salt.b64()}:${derive(password, salt, ROUNDS).b64()}"
    }

    private fun verify(password: String, stored: String): Boolean {
        val (rounds, salt, hash) = stored.split(':')
        return MessageDigest.isEqual(derive(password, Base64.getDecoder().decode(salt), rounds.toInt()), Base64.getDecoder().decode(hash))
    }

    private fun derive(password: String, salt: ByteArray, rounds: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, 256)).encoded

    companion object {
        const val DAY = 86_400_000L
        private const val UNUSED = 365L * DAY
        fun isWeb(device: String) = device.startsWith("web")

        /** "Firefox on Windows", from what a browser says about itself. */
        fun browser(agent: String): String? {
            fun first(vararg names: Pair<String, String>) = names.firstOrNull { it.first in agent }?.second
            // Most of them also claim to be the ones further down.
            val name = first("Edg" to "Edge", "OPR/" to "Opera", "SamsungBrowser" to "Samsung Internet", "Firefox/" to "Firefox", "FxiOS" to "Firefox", "Chrome/" to "Chrome", "CriOS" to "Chrome", "Safari/" to "Safari") ?: return null
            val on = first("iPhone" to "iPhone", "iPad" to "iPad", "Android" to "Android", "Windows" to "Windows", "CrOS" to "Chromebook", "Mac OS X" to "Mac", "Linux" to "Linux")
            return if (on == null) name else "$name on $on"
        }
        private const val ROUNDS = 210_000
        private val DUMMY = "$ROUNDS:${ByteArray(16).b64()}:${ByteArray(32).b64()}"
        private fun ByteArray.b64() = Base64.getEncoder().encodeToString(this)
        fun now() = System.currentTimeMillis()
        fun sha(text: String) = sha(text.toByteArray())
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    }
}
