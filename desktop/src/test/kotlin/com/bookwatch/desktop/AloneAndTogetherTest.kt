package com.bookwatch.desktop

import com.bookwatch.desk.Refused
import com.bookwatch.server.Bench
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.links
import com.bookwatch.shared.sync.unsent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AloneAndTogetherTest : Bench() {
    private fun computer(folder: File = createTempDirectory("computer").toFile(), secrets: Secrets = ForgetfulSecrets()) = Program(folder, secrets)
    private fun Program.ask(action: String, build: JsonObjectBuilder.() -> Unit = {}): JsonElement = runBlocking { desk.act(action, buildJsonObject(build), "UTC") }
    private fun Program.person(company: String, name: String) = ask("save") { put("table", "party"); put("row", buildJsonObject { put("company_id", company); put("name", name) }) }.jsonObject.getValue("id").jsonPrimitive.content
    private fun Program.sync() = runBlocking { syncer.run() }

    @Test
    fun aBusinessRunsWithoutAnyServer() {
        val folder = createTempDirectory("computer").toFile()
        val p = computer(folder)
        val company = p.desk.create("Olive's Carpentry", "Olive", false)
        val state = p.ask("state").jsonObject
        assertEquals("Olive", state.getValue("name").jsonPrimitive.content)
        assertTrue(state.getValue("companies").jsonArray.single().jsonObject.let { it.getValue("local").jsonPrimitive.content == "true" && "sales=edit" in it.getValue("access").jsonPrimitive.content })

        val customer = p.person(company, "Garcia")
        val made = p.ask("newDocument") { put("company", company); put("type", "invoice"); put("party_id", customer) }.jsonObject.getValue("document")
        val invoice = p.ask("saveDocument") {
            put("document", JsonObject(made.jsonObject + ("status" to kotlinx.serialization.json.JsonPrimitive("sent"))))
            put("lines", kotlinx.serialization.json.JsonArray(listOf(buildJsonObject { put("description", "Shelf"); put("qty", 1000); put("unit_price", 1_250_000) })))
        }.jsonObject
        assertEquals(12_500, invoice.getValue("total_cents").jsonPrimitive.long)
        val pay = p.ask("newPayment") { put("id", invoice.getValue("id")) }
        p.ask("savePayment") { put("id", invoice.getValue("id")); put("txn", pay) }
        assertEquals(12_500, p.ask("balances").jsonObject.values.sumOf { it.jsonPrimitive.long })
        assertEquals(400, assertFailsWith<Refused> { p.ask("punchIn") { put("company", company) } }.status)
        val job = p.ask("quickOrder") { put("company", company); put("title", "Porch"); put("party_id", customer) }.jsonObject
        val task = p.ask("addTask") { put("document", job.getValue("id")); put("name", "Electrical") }.jsonObject
        p.ask("punchIn") { put("company", company); put("work_order_id", job.getValue("id")); put("task_id", task.getValue("id")) }; p.ask("punchOut")
        assertEquals(task["id"], p.ask("document") { put("id", job.getValue("id")) }.jsonObject.getValue("time").jsonArray.single().jsonObject["task_id"])

        // A receipt is read here, once.
        val paper = File("../docs/test-receipt.png").readBytes()
        runBlocking { p.desk.receipt(company, "receipt.png", paper) }
        assertEquals(409, assertFailsWith<Refused> { runBlocking { p.desk.receipt(company, "again.png", paper) } }.status)
        val r = p.store.of(Tables.receipt, listOf(company)).single()
        if (System.getProperty("os.name").startsWith("Windows")) assertEquals("River Hardware" to 2097L, r.vendorName to r.totalCents)
        val a = p.store.of(Tables.attachment, listOf(company)).single()
        assertContentEquals(paper, runBlocking { p.sync.open(company, a.id) })

        // It is all there after closing and opening, with a copy for today.
        p.backup(); p.backup()
        assertEquals(1, p.backups.listFiles()!!.size)
        p.stop()
        val again = computer(folder)
        assertEquals(12_500, again.ask("balances").jsonObject.values.sumOf { it.jsonPrimitive.long })
        // Taking away a company that is nowhere else has to be confirmed.
        assertEquals(409, assertFailsWith<Refused> { runBlocking { again.desk.leave(company, false) } }.status)
        assertNotNull(again.store.link(company))
        again.stop()
    }

    @Test
    fun aCompanyMadeHereCanMoveToAServerAndWorksOffline() {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val shop = Shop(port)
        val p = computer()
        val mine = p.desk.create("Side job", "Olive", false)
        val before = p.person(mine, "Made before the server")
        runBlocking { p.accounts.login(shop.owner.url, "owner", "correct horse") }
        assertNull(p.sync())
        assertEquals(setOf(mine, shop.company), p.store.links().map { it.companyId }.toSet())
        // Connecting to a server doesn't send it anything that lives only here.
        val other = shop.ownerPhone()
        assertNull(other.store.link(mine))
        runBlocking { p.accounts.move(mine, p.store.connections().single()) }
        assertNull(p.sync())
        assertEquals(0, p.store.unsent(p.store.link(mine)!!))

        // A phone of the same person gets it, and what it adds arrives here.
        val phone = shop.ownerPhone(); phone.sync(mine)
        assertEquals("Made before the server", phone.store.get(Tables.party, before)!!.name)

        // The server goes away: work goes on, nothing is lost, and nothing is sent twice.
        val url = p.store.connections().single().url
        p.store.exec("UPDATE _connection SET url = ?", listOf("http://localhost:1"))
        assertNotNull(p.sync())
        val offline = p.person(shop.company, "Made offline")
        p.ask("save") { put("table", "party"); put("row", buildJsonObject { put("id", before); put("company_id", mine); put("phone", "555") }) }
        assertNotNull(p.sync())
        assertTrue(p.ask("state").jsonObject.getValue("companies").jsonArray.all { it.jsonObject.getValue("away").jsonPrimitive.content == "true" })
        assertEquals(1, p.store.unsent(p.store.link(shop.company)!!))
        assertFailsWith<IllegalStateException> { runBlocking { p.accounts.signOut(p.store.connections().single()) } }
        p.store.exec("UPDATE _connection SET url = ?", listOf(url))
        assertNull(p.sync()); assertNull(p.sync())
        phone.sync(mine); phone.sync(shop.company)
        assertEquals("555", phone.store.get(Tables.party, before)!!.phone)
        assertEquals(listOf(offline), phone.store.of(Tables.party, listOf(shop.company), "name = 'Made offline'").map { it.id })
        p.stop()
    }

    @Test
    fun savingAndSyncingAtTheSameTimeLosesNothing() {
        val shop = Shop(); val p = computer()
        runBlocking { p.accounts.login(shop.owner.url, "owner", "correct horse") }
        p.sync()
        var done = false
        val back = Thread { while (!done) p.sync() }.apply { start() }
        repeat(60) { p.person(shop.company, "Person $it") }
        done = true; back.join()
        assertNull(p.sync())
        shop.owner.sync(shop.company)
        assertEquals(60, shop.owner.store.of(Tables.party, listOf(shop.company), "name LIKE 'Person %'").size)
        p.stop()
    }

    @Test
    fun onlyItsOwnWindowGetsIn() {
        val p = computer(); p.desk.create("Secret", "Olive", false)
        val s = Service(p); s.start()
        fun open(path: String, build: HttpURLConnection.() -> Unit = {}) = (URI(s.address + path).toURL().openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false; build() }
        assertEquals(403, open("/").responseCode)
        assertEquals(403, open("/?key=wrong").responseCode)
        assertEquals(403, open("/api/v1/desk/state") { requestMethod = "POST"; doOutput = true; outputStream.write("{}".toByteArray()) }.responseCode)
        val cookie = open(s.door.removePrefix(s.address)).let { assertEquals(302, it.responseCode); it.getHeaderField("Set-Cookie") }
        assertTrue("HttpOnly" in cookie && "SameSite=Strict" in cookie, cookie)
        val pass = cookie.substringBefore(';')
        assertTrue("data-desktop" in open("/") { setRequestProperty("Cookie", pass) }.inputStream.readBytes().decodeToString())
        assertTrue("Secret" in open("/api/v1/desk/state") { requestMethod = "POST"; doOutput = true; setRequestProperty("Cookie", pass); outputStream.write("{}".toByteArray()) }.inputStream.readBytes().decodeToString())
        s.stop(); p.stop()
    }

    @Test
    fun windowsKeepsLoginsUnreadable() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val folder = createTempDirectory("secrets").toFile(); val s = WindowsSecrets(folder)
        s.write("one", "a very secret token")
        assertEquals("a very secret token", WindowsSecrets(folder).read("one"))
        assertTrue(folder.listFiles()!!.none { "secret" in it.readText() })
        s.remove("one"); assertNull(s.read("one"))
    }
}
