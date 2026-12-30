package com.bookwatch.server

import com.bookwatch.shared.access.Role
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.sync.Invite
import com.bookwatch.shared.sync.InviteRequest
import com.bookwatch.shared.sync.LinkRequest
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.Session
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LinkedTest : Bench() {
    private fun Phone.desk(s: Session, action: String, q: JsonObject = JsonObject(emptyMap())): JsonElement =
        runBlocking { api(s).post("/desk/$action", JsonObject.serializer(), q, JsonElement.serializer()) }
    private fun JsonElement.get(k: String) = jsonObject.getValue(k)
    private fun JsonElement.text(k: String) = get(k).jsonPrimitive.content

    /** Working for someone with their own server, and seeing it through my own. */
    @Test
    fun anotherServersCompanyShowsThroughMyOwn() {
        val boss = Shop()
        val mine = Shop()
        boss.owner.documents.save(boss.owner.documents.new(boss.company, com.bookwatch.shared.schema.DocType.WORK_ORDER) { title = "Hall" }, emptyList())
        boss.owner.sync(boss.company)
        val invite = runBlocking { boss.owner.api(boss.session).post("/companies/${boss.company}/invites", InviteRequest.serializer(), InviteRequest("Olive", Role.TimeOnly.access), Invite.serializer()) }
        val linked = runBlocking { mine.owner.api(mine.session).post("/links", LinkRequest.serializer(), LinkRequest(boss.owner.url, "olive", "password olive", invite.code), Session.serializer()) }
        assertEquals(setOf(mine.company to "", boss.company to boss.owner.url), linked.companies.map { it.companyId to it.via }.toSet())

        // A new phone that only signs in to my own server gets both, and time recorded for the boss arrives there.
        val phone = Phone(mine.owner.url)
        phone.signIn(runBlocking { phone.api(mine.session).post("/login", LoginRequest.serializer(), LoginRequest("owner", "correct horse", phone.device), Session.serializer()) })
        phone.sync(boss.company)
        val hall = phone.store.list(Tables.document, "title = 'Hall'").single()
        phone.time.punchIn(boss.company, hall.id, at = System.currentTimeMillis() - 7_200_000)
        val e = phone.time.punchOut()
        phone.sync(boss.company)
        boss.owner.sync(boss.company)
        assertEquals(e.endAt, boss.owner.store.get(Tables.timeEntry, e.id)!!.endAt)
        // The boss's rules still hold on the way through.
        assertEquals(0, phone.store.of(Tables.moneyAccount, listOf(boss.company)).size)
        // And it is on my web pages.
        val days = phone.desk(mine.session, "rows", buildJsonObject { put("table", "time_entry"); put("companies", JsonArray(listOf(JsonPrimitive(boss.company)))) })
        assertEquals(listOf(e.id), days.jsonArray.map { it.text("id") })

        // Someone who isn't linked can't use my server to get there.
        val (other, s) = mine.hire("eddie", Role.Office.access)
        assertEquals(403, assertFailsWith<ServerException> { runBlocking { other.api(s).post("/links", LinkRequest.serializer(), LinkRequest(boss.owner.url, "olive", "password olive"), Session.serializer()) } }.status)
        other.signIn(Session(s.token, s.userId, s.username, s.name, false, linked.companies), only = boss.company)
        assertEquals(403, assertFailsWith<ServerException> { other.sync(boss.company) }.status)

        runBlocking { mine.owner.api(mine.session).delete("/links/${boss.company}") }
        assertEquals(1, phone.desk(mine.session, "refresh").get("companies").jsonArray.size)
    }

    @Test
    fun theWebPagesDoTheSameAsThePhone() {
        val shop = Shop()
        val p = shop.owner
        val company = JsonPrimitive(shop.company)
        fun act(name: String, build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = p.desk(shop.session, name, buildJsonObject(build))
        val customer = act("save") { put("table", "party"); put("row", buildJsonObject { put("company_id", company); put("name", "Acme"); put("is_customer", 1) }) }
        val made = act("newDocument") { put("company", company); put("type", DocType.WORK_ORDER); put("party_id", customer.text("id")) }.get("document")
        val order = act("saveDocument") {
            put("document", made)
            put("lines", JsonArray(listOf(buildJsonObject { put("description", "Paint"); put("qty", 2000); put("unit_price", 250_000); put("amount_cents", 1) })))
        }
        assertEquals(5000, order.get("total_cents").jsonPrimitive.long)
        val draft = act("draftInvoice") { put("company", company); put("orders", JsonArray(listOf(order.get("id")))) }
        val invoice = act("commitInvoice") { put("document", draft.get("document")); put("lines", draft.get("lines")); put("timeLines", draft.get("timeLines")); put("orders", JsonArray(listOf(order.get("id")))); put("close", true) }
        val payment = act("newPayment") { put("id", invoice.get("id")) }
        act("savePayment") { put("id", invoice.get("id")); put("txn", payment) }
        p.sync(shop.company)
        assertEquals("paid", p.store.get(Tables.document, invoice.text("id"))!!.status)
        assertEquals("invoiced", p.store.get(Tables.document, order.text("id"))!!.status)
        assertEquals(5000, p.books.balances(shop.company).values.sum())
        assertEquals(p.books.balances(shop.company), act("balances").jsonObject.mapValues { it.value.jsonPrimitive.long })
        val sum = act("summary") { put("from", "$year-01-01"); put("to", "${year + 1}-01-01") }
        assertEquals(5000, sum.get("income").jsonPrimitive.long)
        assertTrue(assertFailsWith<ServerException> { act("delete") { put("table", "document"); put("id", invoice.get("id")) } }.message!!.contains("has payments"))
        // Someone without permission is told so, and nothing changes.
        val (eddie, s) = shop.hire("eddie", Role.TimeOnly.access)
        val refused = assertFailsWith<ServerException> { eddie.desk(s, "save", buildJsonObject { put("table", "party"); put("row", buildJsonObject { put("company_id", company); put("name", "X") }) }) }
        assertEquals("You don't have permission to change customers and suppliers.", refused.message)
        assertEquals(0, eddie.desk(s, "rows", buildJsonObject { put("table", "txn") }).jsonArray.size)
    }
}
