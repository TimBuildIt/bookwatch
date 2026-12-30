package com.bookwatch.shared

import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.domain.People
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Party
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PeopleTest {
    private fun World.someone(n: String, fill: Party.() -> Unit = {}) = Tables.party.new(company) { name = n; fill() }.also { store.save(it) }
    private fun World.boxes(p: Party) = store.get(Tables.party, p.id)!!.let { it.isCustomer to it.isSupplier }

    @Test
    fun theBoxesTickThemselves(): Unit = with(World()) {
        val a = someone("A"); val b = someone("B"); val c = someone("C"); val d = someone("D")
        assertEquals(false to false, boxes(a))
        documents.save(documents.new(company, DocType.QUOTE) { partyId = a.id }, emptyList())
        documents.save(documents.new(company, DocType.PURCHASE_ORDER) { partyId = b.id }, emptyList())
        books.save(Tables.txn.new(company) { type = "income"; date = today; partyId = c.id; amountCents = 5 }, emptyList())
        books.save(Tables.txn.new(company) { type = "expense"; date = today; partyId = d.id; amountCents = 5 }, emptyList())
        assertEquals(listOf(true to false, false to true, true to false, false to true), listOf(a, b, c, d).map { boxes(it) })
        // Paying a customer back doesn't make them a supplier.
        val inv = documents.new(company, DocType.INVOICE) { partyId = a.id; status = "sent" }
        documents.save(inv, listOf(line("x", 1000, 1_000_000)))
        documents.savePayment(inv, documents.newPayment(inv).apply { type = "expense" })
        assertEquals(true to false, boxes(a))
        documents.save(documents.new(company, DocType.BILL) { partyId = a.id }, emptyList())
        assertEquals(true to true, boxes(a))
    }

    @Test
    fun withoutPermissionTheServerTicksThem(): Unit = with(World()) {
        val a = someone("A")
        store.saveLink(store.link(company)!!.copy(connectionId = "x", access = "work=edit"))
        documents.save(documents.new(company, DocType.WORK_ORDER) { partyId = a.id }, emptyList())
        assertEquals(false to false, boxes(a))
    }

    @Test
    fun contactFiles(): Unit = with(World()) {
        val p = someone("Smith, Jones & Co; Ltd") { contact = "Ann Mary Lee"; phone = "555 0100"; email = "ann@example.com"; address = "1 Main St\nSpringfield, IL 62704"; notes = "private" }
        val card = People.vcards(listOf(p))
        listOf(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nN:Lee;Ann Mary;;;\r\nFN:Ann Mary Lee\r\nORG:Smith\\, Jones & Co\\; Ltd\r\n", "TEL;TYPE=VOICE:555 0100\r\n",
            "ADR;TYPE=WORK:;;1 Main St;Springfield;IL;62704;\r\n", "END:VCARD\r\n",
        ).forEach { assertTrue(it in card, card) }
        assertTrue("private" !in card)
        val two = People.vcards(listOf(p, someone("Ünïcödé ".repeat(12))))
        assertEquals(2, Regex("BEGIN:VCARD").findAll(two).count())
        assertTrue(two.split("\r\n").all { it.encodeToByteArray().size <= 75 })
        assertTrue("Ünïcödé ".repeat(12).trim() in two.replace("\r\n ", ""))
        assertEquals(listOf("Smith Jones  Co Ltd.vcf", "contacts.vcf"), listOf(People.fileName(listOf(p)), People.fileName(listOf(p, p))))
    }

    @Test
    fun aCustomersTruckKnowsItsInvoices(): Unit = with(World()) {
        val truck = Tables.asset.new(company) { name = "F-150"; partyId = customer.id; meterUnit = "mi" }; val van = Tables.asset.new(company) { name = "Van"; meterUnit = "mi" }
        store.save(truck, van)
        val inv = documents.new(company, DocType.INVOICE) { partyId = customer.id; assetId = truck.id; meter = 610_000; meterUnit = "mi" }
        // The last line is for the other one, read in kilometers.
        documents.save(inv, listOf(line("Brakes", 1000, 2_000_000), line("Oil", 1000, 500_000), line("Wipers", 1000, 300_000) { assetId = van.id; meter = 160_934; meterUnit = "km" }))
        val t = books.vehicles.work(truck).single(); val v = books.vehicles.work(van).single()
        assertEquals(listOf(25_000L, 610_000L, 2), listOf(t.cents, t.meter, t.lines.size.toLong()))
        assertEquals(listOf(3000L, 100_000L, 1), listOf(v.cents, v.meter, v.lines.size.toLong()))
        books.saveEvent(Tables.assetEvent.new(company) { assetId = truck.id; kind = "fuel"; date = today; meter = 600_000 }, null, false)
        assertEquals(610_000, books.vehicles.meter(truck, books.events(truck.id)))
        store.save(Tables.servicePlan.new(company) { assetId = truck.id; name = "Oil"; everyMeter = 50_000; lastMeter = 550_000 })
        assertEquals("F-150 (Acme): Oil", reminders.all(listOf(company)).single { it.table == "asset" }.title)
        documents.delete(store.get(Tables.document, inv.id)!!)
        assertEquals(0, books.vehicles.work(van).size)
        // Switching the units leaves readings alone.
        books.setUnits(company, Units.Metric)
        assertEquals("mi", store.get(Tables.asset, truck.id)!!.meterUnit)
    }

    @Test
    fun vehiclesAndPurchaseOrdersReachTheInvoice(): Unit = with(World()) {
        rate(6000).also { r -> store.save(store.get(Tables.company, company)!!.apply { rateId = r.id }) }
        val truck = Tables.asset.new(company) { name = "Truck" }; val van = Tables.asset.new(company) { name = "Van" }
        store.save(truck, van)
        fun order(a: String, po: String, m: Long) = documents.new(company, DocType.WORK_ORDER) { partyId = customer.id; title = po; assetId = a; poNumber = po; meter = m }.also { documents.save(it, listOf(line("Part $po", 1000, 10_000))) }
        val one = order(truck.id, "P1", 100); val two = order(van.id, "P2", 200)
        worked(one.id, 20, 8, 9); worked(two.id, 20, 10, 12)
        fun draft(vararg o: com.bookwatch.shared.schema.Document) = billing.draft(company, null, o.toList(), null, LaborLines.PerDay, 0, periods)
        draft(one).let { d -> assertEquals(listOf(truck.id, "P1", 100L), listOf(d.document.assetId, d.document.poNumber, d.document.meter)); assertTrue(d.lines.all { it.assetId == null }) }
        val both = draft(one, two)
        assertEquals(null to "", both.document.assetId to both.document.poNumber)
        assertEquals(listOf(Triple("labor", truck.id, "P1"), Triple("labor", van.id, "P2"), Triple("other", truck.id, "P1"), Triple("other", van.id, "P2")), both.lines.map { Triple(it.kind, it.assetId, it.poNumber) })
        assertEquals(listOf(1000L, 2000L), both.lines.filter { it.kind == "labor" }.map { it.qty })
    }

    @Test
    fun anEmptyTitleSaysWhatIsOnIt(): Unit = with(World()) {
        val d = documents.new(company, DocType.INVOICE)
        documents.save(d, listOf(line("ALTERNATOR", 1000, 900_000), line("Belt", 1000, 100_000)))
        assertEquals("Alternator and Belt", store.get(Tables.document, d.id)!!.title)
    }
}
