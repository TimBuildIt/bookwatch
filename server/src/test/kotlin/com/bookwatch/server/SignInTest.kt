package com.bookwatch.server

import com.bookwatch.shared.access.Role
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.sync.Api
import com.bookwatch.shared.sync.EndSignIns
import com.bookwatch.shared.sync.History
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.PasswordChange
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SignIn
import com.bookwatch.shared.sync.SignIns
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SignInTest : Bench() {
    private val firefox = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private val safari = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

    private fun Phone.list(s: Session): List<SignIn> = runBlocking { api(s).get("/sessions", SignIns.serializer()).list }
    private fun Phone.end(s: Session, vararg ids: String) = runBlocking { api(s).post("/sessions/end", EndSignIns.serializer(), EndSignIns(ids.toList()), SignIns.serializer()).list }
    private fun Phone.desk(s: Session, action: String, q: JsonObject): JsonElement = runBlocking { api(s).post("/desk/$action", JsonObject.serializer(), q, JsonElement.serializer()) }
    private fun refused(run: () -> Unit) = assertFailsWith<ServerException> { run() }.status

    private fun browser(url: String, agent: String, device: String, user: String = "owner", password: String = "correct horse"): Session = runBlocking {
        val text = http.post("$url/api/v1/login") { header("User-Agent", agent); header("Content-Type", "application/json"); setBody(com.bookwatch.shared.sync.ApiJson.encodeToString(LoginRequest.serializer(), LoginRequest(user, password, device, "Web browser"))) }.bodyAsText()
        com.bookwatch.shared.sync.ApiJson.decodeFromString(Session.serializer(), text)
    }

    @Test
    fun aSignInCanBeEndedAndIsRemembered() {
        val shop = Shop(); val a = shop.owner
        val web = browser(a.url, firefox, "web-1")
        val lost = shop.ownerPhone()
        val found = a.list(shop.session)
        assertEquals("Firefox on Windows", found.single { it.web && it.device.startsWith("Firefox") }.device)
        assertTrue(found.all { it.ended == 0L } && found.count { it.current } == 1, "$found")

        val phone = found.single { it.device == "App" }
        val after = a.end(shop.session, phone.id).single { it.id == phone.id }
        assertTrue(after.ended > 0); assertEquals("Ended by Olive", after.how)
        // That phone can't get or send anything any more, and keeps what it has.
        lost.store.save(Tables.party.new(shop.company) { name = "Written after" })
        assertEquals(401, refused { lost.sync(shop.company) })
        assertEquals(1, lost.store.dirtyCount(shop.company))
        assertEquals(1, a.list(web).count { it.current && it.device == "Firefox on Windows" })

        // Signing in again on the same browser replaces the sign-in; signing out ends it. Both stay on the list.
        val again = browser(a.url, firefox, "web-1")
        assertEquals(401, refused { a.list(web) })
        runBlocking { a.api(again).post("/logout", JsonObject.serializer(), JsonObject(emptyMap()), JsonElement.serializer()) }
        assertEquals(setOf("Signed in again", "Signed out"), a.list(shop.session).filter { it.device == "Firefox on Windows" }.map { it.how }.toSet())
    }

    @Test
    fun othersOnlySeeAndEndTheirOwn() {
        val shop = Shop(); val a = shop.owner
        val (ed, session) = shop.hire("eddie", Role.Office.access)
        val other = browser(a.url, safari, "web-2", "eddie", "password eddie")
        assertEquals(setOf("eddie"), ed.list(session).map { it.username }.toSet())
        assertEquals("Safari on iPhone", ed.list(session).single { it.web }.device)
        val owners = a.list(shop.session).filter { it.username == "owner" }
        assertTrue(owners.isNotEmpty())
        assertEquals(404, refused { ed.end(session, owners[0].id) })
        assertEquals(404, refused { ed.end(session, ed.list(session).single { it.web }.id, owners[0].id) })
        assertEquals(1, ed.list(other).count { it.current }) // one wrong id ends nothing
        ed.end(session, ed.list(session).single { it.web }.id)
        assertEquals(401, refused { ed.list(other) })
        // The owner of the server ends anyone's.
        a.end(shop.session, a.list(shop.session).single { it.username == "eddie" && it.ended == 0L }.id)
        assertEquals(401, refused { ed.list(session) })
    }

    @Test
    fun theHistorySaysWhichSignInMadeAChange() {
        val shop = Shop(); val a = shop.owner; val b = shop.ownerPhone()
        val one = browser(a.url, firefox, "web-1"); val two = browser(a.url, safari, "web-2")
        fun add(s: Session, name: String) = a.desk(s, "save", buildJsonObject { put("table", "party"); put("row", buildJsonObject { put("company_id", shop.company); put("name", name) }) })
        add(one, "From Firefox"); add(two, "From Safari")
        b.store.save(Tables.party.new(shop.company) { name = "From the phone" }); b.sync(shop.company)

        val all = runBlocking { a.sync.history(shop.company, 0)!! }
        val told = History.tell(all, "$", TimeZone.UTC).filter { it.table == "party" }.associate { it.title to it.device }
        assertEquals(mapOf("From Firefox" to "Firefox on Windows", "From Safari" to "Safari on iPhone", "From the phone" to "App"), told)
        val safariId = a.list(two).single { it.current }.id
        val only = runBlocking { a.sync.history(shop.company, 0, safariId)!! }
        assertEquals(listOf("From Safari"), only.entries.map { it.row["name"]!!.jsonPrimitive.content })
        // The page asks the same way.
        assertEquals("Safari on iPhone", a.desk(one, "history", buildJsonObject { put("company", shop.company); put("session", safariId) }).jsonObject["device"]!!.jsonPrimitive.content)
    }

    @Test
    fun aNewPasswordEndsTheOthersAndThePageKeepsWorking() {
        val shop = Shop(); val a = shop.owner; val b = shop.ownerPhone()
        val web = browser(a.url, firefox, "web-1")
        fun add(name: String) = a.desk(web, "save", buildJsonObject { put("table", "party"); put("row", buildJsonObject { put("company_id", shop.company); put("name", name) }) })
        add("Before")
        runBlocking { Api(http, a.url, web.token).post("/password", PasswordChange.serializer(), PasswordChange("correct horse", "battery staple"), JsonElement.serializer()) }
        assertEquals(401, refused { b.sync(shop.company) })
        assertTrue(a.list(web).filter { !it.current }.all { it.how == "Password changed" })
        // The page's own copy of the books has to go on reaching the server, or changes would wait in it unseen.
        add("After")
        assertEquals(setOf("Before", "After"), shop.server.first.db.tx { c -> c.query("SELECT name FROM party") { it.getString(1) } }.toSet())
    }

    @Test
    fun signInsFromAnOlderServerGoOnWorking() {
        val shop = Shop(); val a = shop.owner
        val before = shop.server.first.db.tx { c ->
            c.run("ALTER TABLE _token DROP COLUMN session"); c.run("ALTER TABLE _log DROP COLUMN session"); c.run("DELETE FROM _session"); c.run("DELETE FROM _migration")
            c.query("SELECT count(*) FROM _log") { it.getLong(1) }.first()
        }
        val again = shop.server.first.reopen()
        assertEquals(before, again.tx { c -> c.query("SELECT count(*) FROM _log") { it.getLong(1) }.first() })
        assertEquals(1, a.list(shop.session).count { it.current })
        a.store.save(Tables.party.new(shop.company) { name = "New" }); a.sync(shop.company)
        assertEquals(1, runBlocking { a.sync.history(shop.company, 0, a.list(shop.session).single { it.current }.id)!! }.entries.size)
        assertTrue(runBlocking { a.sync.history(shop.company, 0)!! }.entries.size > 1)
        again.close()
    }
}
