package com.bookwatch.shared

import com.bookwatch.shared.access.Access
import com.bookwatch.shared.access.Role
import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.Units
import com.bookwatch.shared.domain.Books
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.money.formatPrice
import com.bookwatch.shared.money.lineAmount
import com.bookwatch.shared.money.parseDecimal
import com.bookwatch.shared.money.parseMoney
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveLink
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class TimeAndStoreTest {
    private val w = World()

    @Test
    fun punchingInAndOutWithABreak(): Unit = with(w) {
        val job = order("Shed")
        assertFailsWith<BookException> { time.punchIn(company, null) }
        time.punchIn(company, job.id, at = at(28, 8))
        assertFailsWith<BookException> { time.punchIn(company, job.id) }
        clock = at(28, 10); time.pauseOrResume()
        clock = at(28, 11); time.pauseOrResume()
        clock = at(28, 12); time.punchOut()
        assertNull(time.running())
        val sheet = time.timesheet(listOf(company), LocalDate(2026, 12, 28), LocalDate(2026, 12, 29), periods)
        assertEquals(3.hours, sheet.worked(LocalDate(2026, 12, 28), LocalDate(2026, 12, 29)))
        // Punching out while on a break ends the entry where the break began.
        time.punchIn(company, job.id, at = at(28, 12))
        clock = at(28, 13); time.pauseOrResume()
        clock = at(28, 15)
        assertEquals(at(28, 13), time.punchOut().endAt)
    }

    @Test
    fun timeForAnotherCompanyIsAlsoKeptInMyOwn(): Unit = with(w) {
        val boss = store.createLocalCompany("Big Builder", "Me", false).id
        store.saveLink(store.link(boss)!!.copy(mirrorTo = company))
        time.punchIn(boss, order("Hall", boss, null).id, at = at(28, 8))
        assertEquals(0, store.of(Tables.timeEntry, listOf(company)).size)
        val e = time.punchOut()
        val copy = store.of(Tables.timeEntry, listOf(company)).single()
        assertEquals(TimeBook.mirrorId(e.id), copy.id)
        assertEquals("Big Builder", store.get(Tables.party, copy.partyId)!!.name)
        // Changing the original changes the copy instead of adding another.
        e.startAt = at(28, 9); time.save(e)
        assertEquals(at(28, 9), store.of(Tables.timeEntry, listOf(company)).single().startAt)
        // Seen together, the hours count once.
        assertEquals(1, time.entries(listOf(company, boss)).size)
        assertEquals(1, time.entries(listOf(company)).size)
        time.delete(e)
        assertEquals(0, store.of(Tables.timeEntry, listOf(company)).size)
    }

    @Test
    fun onlyChangedColumnsAreSentAndNewerChangesStayQueued(): Unit = with(w) {
        store.dirty(company, 1000).forEach { store.acknowledge(it.table.name, it.row.id, it.mutation, 1) }
        assertEquals(0, store.dirtyCount(company))
        customer.phone = "555"
        store.save(customer)
        val sent = store.dirty(company, 10).single()
        assertEquals(setOf("phone"), sent.columns)
        // Edited again before the server answered: that edit must not be lost.
        customer.email = "a@b.c"
        store.save(customer)
        store.acknowledge("party", customer.id, sent.mutation, 2)
        assertEquals(setOf("phone", "email"), store.dirty(company, 10).single().columns)
        // A row arriving from the server keeps the unsent local values.
        store.receive(Tables.party, company, customer.id, mapOf("name" to "Acme Inc", "phone" to "999"), 3)
        val now = store.get(Tables.party, customer.id)!!
        assertEquals("Acme Inc" to "555", now.name to now.phone)
        // Another company's server can't touch it.
        store.receive(Tables.party, "00000000-0000-4000-8000-000000000000", customer.id, mapOf("name" to "Evil"), 9)
        assertEquals("Acme Inc", store.get(Tables.party, customer.id)!!.name)
        assertFailsWith<IllegalStateException> { store.save(now.apply { companyId = "x" }) }
    }

    /** A page that saves by itself stores the same row over and over. */
    @Test
    fun savingAgainKeepsAChangeThatWasTakenBack(): Unit = with(w) {
        val made = Tables.party.new(company) { name = "Acme"; phone = "1" }.also { store.save(it) }
        listOf(made, store.get(Tables.party, made.id)!!).forEach { p ->
            p.phone = "2"; store.save(p); p.phone = "1"; store.save(p)
            assertEquals("1", store.get(Tables.party, p.id)!!.phone)
            store.save(store.get(Tables.party, p.id)!!.apply { email = "x${p.phone}" }); p.phone = "3"; store.save(p)
            assertEquals("3" to "x1", store.get(Tables.party, p.id)!!.let { it.phone to it.email })
            // What didn't get stored isn't taken for known.
            runCatching { store.tx { p.name = "Other"; store.save(p); error("stop") } }
            store.save(p)
            assertEquals("Other", store.get(Tables.party, p.id)!!.name)
            p.phone = "1"; p.name = "Acme"; store.save(p)
        }
    }

    @Test
    fun anOpenPageDoesNotPutBackWhatChangedBehindIt(): Unit = with(w) {
        val p = Tables.party.new(company) { name = "Acme"; phone = "1" }.also { store.save(it) }
        val page = store.get(Tables.party, p.id)!!
        store.save(store.get(Tables.party, p.id)!!.apply { phone = "2"; email = "new" })
        page.name = "Acme Inc"
        store.save(page)
        assertEquals(listOf("Acme Inc", "2", "new"), store.get(Tables.party, p.id)!!.let { listOf(it.name, it.phone, it.email) })
        assertEquals("2", page.phone)
        // A save that was rolled back can be repeated.
        page.name = "Third"
        runCatching { store.tx { store.save(page); error("no") } }
        assertEquals("Acme Inc", store.get(Tables.party, p.id)!!.name)
        store.save(page)
        assertEquals("Third", store.get(Tables.party, p.id)!!.name)
    }

    @Test
    fun moneyIsExact() {
        assertEquals(123_450, parseMoney("$1,234.50"))
        assertEquals(-500, parseMoney("-5"))
        assertNull(parseMoney("1.234"))
        assertNull(parseMoney("abc"))
        assertEquals(34_590, parseDecimal("3.459", 4))
        assertEquals("$0.0375", formatPrice(375))
        assertEquals("$75.00", formatPrice(750_000))
        assertEquals(1500, lineAmount(400_000, 375)) // 400 screws at 3.75¢
        assertEquals(4497, lineAmount(13_000, 34_590)) // 13 gal at $3.459
        assertEquals(1100, lineAmount(1000, 100_000, 10_000))
    }

    @Test
    fun mpgWaitsForAFullTank(): Unit = with(w) {
        fun fuel(miles: Long, gallons: Long, full: Boolean = true) = Tables.assetEvent.new(company) { kind = "fuel"; date = today; meter = miles * 10; qty = gallons * 1000; fullTank = full }
        val a = fuel(1000, 10); val b = fuel(1100, 5, full = false); val c = fuel(1300, 10)
        assertEquals(mapOf(c.id to 200L), Books.economy(listOf(c, a, b), "mi", Units.Imperial))
        // The same tank for a company that has gone metric: 300 mi on 15 gal is 11.8 L/100 km.
        assertEquals(mapOf(c.id to 118L), Books.economy(listOf(c, a, b), "mi", Units.Metric))
        // 500 km on 40 L, and an engine that ran 10 hours on them.
        fun liters(at: Long, l: Long) = fuel(at, l).apply { fuelUnit = "L" }
        val x = liters(1000, 30); val y = liters(1500, 40); val z = liters(1010, 40)
        assertEquals(mapOf(y.id to 80L), Books.economy(listOf(x, y), "km", Units.Metric))
        assertEquals(mapOf(y.id to 294L), Books.economy(listOf(x, y), "km", Units.Imperial))
        assertEquals(mapOf(z.id to 40L), Books.economy(listOf(x, z), "hr", Units.Metric))
        // Liters after gallons on the same truck still add up.
        assertEquals(mapOf(y.id to 294L), Books.economy(listOf(fuel(1000, 30), y), "km", Units.Imperial))
    }

    @Test
    fun switchingUnitsLeavesRecordsAlone(): Unit = with(w) {
        store.save(store.get(Tables.company, company)!!.apply { mileagePrice = 7_000 })
        fun trip(day: Int, tenths: Long, unit: String? = null) = Tables.timeEntry.new(company) {
            startAt = 1_796_000_000_000 + day * 86_400_000L; endAt = startAt + 3_600_000; mileageTenths = tenths
            mileageUnit = unit ?: Units.of(store.get(Tables.company, company)).distance; time.assign(this, customer.id, null); store.save(this)
        }
        val before = trip(1, 100)
        val old = before.values.toMap()
        books.setUnits(company, Units.Metric)
        // 70 cents a mile is 43.5 cents a kilometer.
        assertEquals(4_350, store.get(Tables.company, company)!!.mileagePrice)
        val after = trip(2, 100)
        assertEquals("km" to 4_350L, after.mileageUnit to after.mileagePrice)
        // An older app still counts in miles; it gets the price for a mile.
        val older = trip(3, 100, "mi")
        assertEquals(7_001, older.mileagePrice)
        val e = store.get(Tables.timeEntry, before.id)!!
        assertEquals(listOf(old["mileage_tenths"], old["mileage_unit"], old["mileage_price"]), listOf(e.mileageTenths, e.mileageUnit, e.mileagePrice))
        // On an invoice, miles and kilometers are never added together.
        val lines = billing.draft(company, customer.id, emptyList(), null, LaborLines.Total, 0, periods).lines.filter { it.kind == "mileage" }
        assertEquals(setOf(Triple("mi", 10_000L, 700L), Triple("km", 10_000L, 435L)), lines.map { Triple(it.unit, it.qty, it.amountCents) }.toSet())
    }

    @Test
    fun fuelBecomesAnExpenseAndGoesWithIt(): Unit = with(w) {
        val truck = Tables.asset.new(company) { name = "Truck"; meterUnit = "mi" }
        store.save(truck, Tables.servicePlan.new(company) { assetId = truck.id; name = "Oil"; everyMeter = 50_000; lastMeter = 100_000 })
        val e = Tables.assetEvent.new(company) { assetId = truck.id; kind = "fuel"; date = today; meter = 146_000; qty = 10_000; costCents = 3500 }
        books.saveEvent(e, bank, true)
        assertEquals(-3500, books.balances(company)[bank])
        val t = store.get(Tables.txn, e.txnId)!!
        assertEquals("Vehicle and fuel", store.get(Tables.category, t.categoryId)!!.name)
        assertEquals(listOf("Truck: Oil"), reminders.all(listOf(company)).map { it.title })
        e.costCents = 4000
        books.saveEvent(e, bank, true)
        assertEquals(1, store.list(Tables.txn).size)
        books.deleteEvent(e)
        assertEquals(0, books.balances(company)[bank])
    }

    @Test
    fun anEmployeeOnlySeesAndChangesTheirOwnTime() {
        val a = Access.decode(Role.TimeOnly.access, "me")
        val none = { _: String, _: String -> null }
        assertTrue(a.sees("time_entry", mapOf("member_id" to "me"), none))
        assertFalse(a.sees("time_entry", mapOf("member_id" to "you"), none))
        assertFalse(a.sees("txn", emptyMap(), none))
        assertFalse(a.sees("document", mapOf("type" to "invoice", "status" to "sent"), none))
        assertTrue(a.sees("document", mapOf("type" to "work_order", "status" to "open"), none))
        assertTrue("total_cents" in a.hidden("document", mapOf("type" to "work_order")))
        assertTrue("rate_cents" in a.hidden("time_entry", emptyMap()))
        assertTrue("phone" in a.hidden("party", emptyMap()))
        assertNull(a.refusal("time_entry", null, mapOf("member_id" to "me"), none))
        assertNotNull(a.refusal("time_entry", null, mapOf("member_id" to "you"), none))
        assertNotNull(a.refusal("time_entry", mapOf("member_id" to "me", "invoice_id" to "x"), mapOf("member_id" to "me"), none))
        assertNotNull(a.refusal("member", null, emptyMap(), none))
        assertEquals(Role.Field.access.split(",").toSet(), Access.decode(Role.Field.access, "me").encode().split(",").toSet())
        // Unknown areas from a newer server are ignored, not guessed at.
        assertFalse(Access.decode("rockets=edit,time=boss", "me").own(com.bookwatch.shared.access.Area.Time))
    }
}
