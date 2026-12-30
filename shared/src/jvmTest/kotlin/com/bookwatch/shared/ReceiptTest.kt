package com.bookwatch.shared

import com.bookwatch.shared.domain.BookException
import com.bookwatch.shared.domain.ReceiptLine
import com.bookwatch.shared.domain.ReceiptParser
import com.bookwatch.shared.schema.Tables
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReceiptTest {
    private fun parse(text: String, vararg known: String) = ReceiptParser.parse(text.trimIndent(), known.toList(), "2026-12-28")

    @Test
    fun hardwareStore() {
        val g = parse(
            """
            RECEIPT
            RIVERSIDE HARDWARE #112
            48 Mill Rd   (717) 555-0142
            12/14/26 09:41 AM
            045242-1 2X4X8 STUD          3 @ 4.98    14.94
            DECK SCREWS 5LB   32.97 T
            SUBTOTAL   47.91
            SALES TAX 6%   2.87
            TOTAL   ${'$'}50.78
            VISA  50.78
            CHANGE 0.00
            """,
        )
        assertEquals("RIVERSIDE HARDWARE #112", g.vendor)
        assertEquals("2026-12-14", g.date)
        assertEquals(5078L to 287L, g.totalCents to g.taxCents)
        assertEquals(listOf(ReceiptLine("2X4X8 STUD", 1494, 3000, "045242-1"), ReceiptLine("DECK SCREWS 5LB", 3297)), g.lines)
    }

    @Test
    fun totalOnItsOwnLineAndKnownSupplier() {
        val g = parse(
            """
            Order confirmation
            Sold to: Me
            Thanks for shopping at Fasten-All Supply Co.
            December 3, 2026
            Hex bolts 1/2   ${'$'}1,204.50
            Total
            ${'$'}1,204.50
            """,
            "Fastenall Supply", "Bob",
        )
        assertEquals("Fastenall Supply", g.vendor)
        assertEquals("2026-12-03", g.date)
        assertEquals(120_450, g.totalCents)
    }

    @Test
    fun fuelPump() {
        val g = parse("SUNNY GAS\n2026-12-01\nGALLONS 13.002\nPRICE/GAL 3.459\nFUEL TOTAL 44.97\nTOTAL GALLONS 13.00")
        assertEquals(4497, g.totalCents)
    }

    @Test
    fun rubbishIsNotAnError() {
        assertEquals(0, parse("").totalCents)
        assertEquals("", parse("$$%\n12\n99/99/2026").vendor)
        assertEquals(null, parse("99/99/2026 01/05/2031").date)
    }

    @Test
    fun approvingPutsItInTheBooksOnce(): Unit = with(World()) {
        val item = Tables.item.new(company) { name = "2X4X8 STUD" }
        store.save(item)
        val r = books.suggest(company, "RIVERSIDE HARDWARE\n12/14/2026\n2x4x8 stud 3 @ 4.98 14.94\nGloves 5.00\nTax 1.20\nTotal 21.14", "phone", "hash")
        assertEquals(item.id, ReceiptParser.decode(r.lines)[0].itemId)
        store.save(r, Tables.attachment.new(company) { ownerTable = "receipt"; ownerId = r.id; name = "a.jpg" })
        val t = books.approve(r)
        assertEquals(2114, t.amountCents)
        assertEquals(2114, books.splits(t.id).sumOf { it.amountCents })
        assertEquals(3000, books.stock(company)[item.id])
        assertEquals(49_800, store.list(Tables.itemVendor).single().price)
        assertEquals("txn" to t.id, store.list(Tables.attachment).single().let { it.ownerTable to it.ownerId })
        assertFailsWith<BookException> { books.approve(store.get(Tables.receipt, r.id)!!) }
        // The next one from there already knows the supplier.
        assertEquals(t.partyId, books.suggest(company, "Riverside Hardware\nTotal 5.00", "phone", "h2").partyId)
        books.delete(t)
        assertEquals("review", store.get(Tables.receipt, r.id)!!.status)
        assertEquals(0, books.balances(company)[bank])
    }

    // ---- Checks and which way the money went

    private fun ours(text: String, vararg known: String) = ReceiptParser.parse(text.trimIndent(), known.toList(), "2026-12-28", listOf("Olive's Carpentry LLC", "Olive Green"))

    private val garcia = """
        MARIA GARCIA                         1187
        14 Oak Lane               DATE 12/14/2026
        Springfield, IL 62704
        PAY TO THE
        ORDER OF  Olives Carpentry     $ 1,250.00
        One thousand two hundred fifty and 00/100  DOLLARS
        FIRST NATIONAL BANK
        MEMO Kitchen shelves INV-0042    Maria Garcia
        021000021 000123456789 1187
        """

    @Test
    fun aCheckToUsIsMoneyIn() {
        val g = ours(garcia)
        assertEquals(listOf("check", "income", "MARIA GARCIA", "1187", "2026-12-14"), listOf(g.kind, g.direction, g.vendor, g.checkNumber, g.date))
        assertEquals(125_000, g.totalCents)
        assertEquals("Kitchen shelves INV-0042 Maria Garcia", g.memo)
        // Made out to a person in the company, and the figures couldn't be read.
        val words = ours("Bob Hill 204\nPay to the order of Olive Green\nTwo hundred five and 50/100 Dollars\n|: 021000021 |: 55512 204")
        assertEquals(listOf("income", "Bob Hill", "204", 20_550L), listOf(words.direction, words.vendor, words.checkNumber, words.totalCents))
    }

    @Test
    fun aCheckFromUsIsMoneyOut() {
        val g = ours("OLIVE'S CARPENTRY LLC 5021\n12 Mill Road\n12/01/2026\nPAY TO THE ORDER OF Springfield Lumber Co. $ 612.50\nSix hundred twelve and 50/100 DOLLARS\nFOR lumber\n021000021 9988776655 5021")
        assertEquals(listOf("check", "expense", "Springfield Lumber Co", "5021", 61_250L), listOf(g.kind, g.direction, g.vendor, g.checkNumber, g.totalCents))
    }

    @Test
    fun aCheckBetweenStrangersIsAsked() {
        val g = ours("J SMITH 88\nPAY TO THE ORDER OF Q Zzz 40.00\nForty and 00/100 dollars")
        assertEquals(listOf("check", "", "J SMITH", "Q Zzz"), listOf(g.kind, g.direction, g.payer, g.payee))
        // Wiring details at the bottom of an invoice don't make it a check.
        assertEquals("invoice", ours("ACME SUPPLY\nInvoice 100\nWidget 5.00\nTotal 5.00\nPay to: Acme Supply, routing 021000021").kind)
    }

    @Test
    fun invoicesKnowWhoSoldAndWhoBought() {
        val bought = ours("ACME SUPPLY\nInvoice # A-1001\nBill to: Olive's Carpentry\nPO # 7731\nHinges 12.00\nTotal 12.00")
        assertEquals(listOf("expense", "ACME SUPPLY", "A-1001", "7731"), listOf(bought.direction, bought.vendor, bought.theirNumber, bought.poNumber))
        val sold = ours("OLIVE'S CARPENTRY\nInvoice INV-0042\nBill To: Ship To:\nGarcia Family Garcia Family\nShelves 300.00\nTotal 300.00")
        assertEquals("income" to "Garcia Family", sold.direction to sold.vendor)
        assertEquals("income" to "Garcia Family", ours("Payment received from Garcia Family\nAmount 300.00").let { it.direction to it.vendor })
        assertEquals("expense", ours("CITY CLERK\nReceived from: Olive's Carpentry\nPermit 45.00\nTotal 45.00").direction)
        assertEquals("", ours("P.O. Box 881\nThing 1.00").poNumber)
    }

    @Test
    fun aRefundIsMoneyBack() {
        val g = ours("RIVERSIDE HARDWARE\nREFUND\nDECK SCREWS -8.99\nTAX -0.54\nTOTAL -9.53")
        assertEquals(listOf("expense", -953L, -54L, -899L), listOf(g.direction, g.totalCents, g.taxCents, g.lines.single().amountCents))
        assertEquals(500, ours("SHOE STORE\nLaces 5.00\nTotal 5.00\nNo returns or refunds after 30 days").totalCents)
    }

    // ---- What was bought

    @Test
    fun partNumbersQuantitiesAndPrices() {
        val g = parse(
            """
            TRUCK PARTS INC
            Qty Part Description Price Amount
            2 FL3Z-10346-A Alternator assembly 89.99 179.98
            1 K060841 Serpentine belt 24.50 24.50
            3 Hose clamp 1.25 3.75
            Subtotal 208.23
            Total 208.23
            """,
        )
        assertEquals(
            listOf(ReceiptLine("Alternator assembly", 17_998, 2000, "FL3Z-10346-A"), ReceiptLine("Serpentine belt", 2450, 1000, "K060841"), ReceiptLine("Hose clamp", 375, 3000)), g.lines,
        )
    }

    @Test
    fun anOnlineOrder() {
        val g = parse(
            """
            eBay
            Order number: 12-34567-89012
            Dec 3, 2026
            OEM Ford F-150 Alternator 2015-2018
            Item number: 144455566677
            Quantity: 1
            US ${'$'}89.99
            Brake pads front ceramic set
            Item number: 155566677788
            Quantity: 2
            US ${'$'}60.00
            Subtotal US ${'$'}149.99
            Shipping US ${'$'}10.00
            Order total US ${'$'}159.99
            """,
        )
        assertEquals("eBay" to "12-34567-89012", g.vendor to g.theirNumber)
        assertEquals(15_999, g.totalCents)
        assertEquals(listOf(ReceiptLine("OEM Ford F-150 Alternator 2015-2018", 8999, 1000, "144455566677"), ReceiptLine("Brake pads front ceramic set", 6000, 2000, "155566677788")), g.lines)
        assertEquals("OEM Ford F-150 Alternator and Brake pads front ceramic set", ReceiptParser.summary(g.lines.map { it.description to it.amountCents }))
    }

    @Test
    fun titlesAreShort() {
        fun t(vararg s: Pair<String, Long>) = ReceiptParser.summary(s.toList())
        assertEquals("", t())
        assertEquals("Paint roller", t("PAINT ROLLER" to 649))
        assertEquals("Drill, Saw, Tape and 2 more", t("Tape" to 3, "Drill" to 9, "Glue" to 1, "Saw" to 5, "Nut" to 1))
    }

    @Test
    fun oldLinesStillRead() = assertEquals(listOf(ReceiptLine("Nut", 5, 1000, "N1")), ReceiptParser.decode("""[{"description":"Nut","amountCents":5,"partNumber":"N1","something":"new"}]"""))

    // ---- Into the books

    @Test
    fun aCustomersCheckPaysTheirInvoice(): Unit = with(World()) {
        store.save(store.get(Tables.company, company)!!.apply { name = "Olive's Carpentry" })
        val maria = Tables.party.new(company) { name = "Maria Garcia" }.also { store.save(it) }
        val inv = documents.new(company, "invoice") { partyId = maria.id; status = "sent" }
        documents.save(inv, listOf(line("Shelves", 1000, 12_500_000)))
        val r = books.suggest(company, garcia.trimIndent(), "phone", "h").also { store.save(it) }
        assertEquals(listOf("income", maria.id, inv.id, bank), listOf(r.direction, r.partyId, r.documentId, r.accountId))
        val t = books.approve(r)
        assertEquals(listOf("income", "Check", "1187", inv.id), listOf(t.type, t.method, t.checkNumber, t.documentId))
        assertEquals("paid", store.get(Tables.document, inv.id)!!.status)
        assertEquals(125_000, books.balances(company)[bank])
        assertEquals(true to false, store.get(Tables.party, maria.id)!!.let { it.isCustomer to it.isSupplier })
        books.delete(t)
        assertEquals("sent", store.get(Tables.document, inv.id)!!.status)
    }

    @Test
    fun anUnclearCheckWaitsForAnAnswer(): Unit = with(World()) {
        val r = books.suggest(company, "J SMITH 88\nPAY TO THE ORDER OF Q Zzz 40.00\n12/01/2026\nForty and 00/100 dollars", "phone", "h")
        assertEquals("Say whether this money came in or went out.", books.problem(r))
        assertEquals("Q Zzz", books.turn(r, "expense").vendorName)
        assertEquals("J Smith", books.turn(r, "income").vendorName)
        val t = books.approve(r)
        assertEquals("income" to 4000L, t.type to t.amountCents)
    }

    @Test
    fun linesKeepTheirPurchaseOrderAndVehicle(): Unit = with(World()) {
        val truck = Tables.asset.new(company) { name = "Truck" }; val van = Tables.asset.new(company) { name = "Van" }
        val belt = Tables.item.new(company) { name = "Serpentine belt"; partNumber = "K-060841" }
        store.save(truck, van, belt)
        val r = books.suggest(company, "TRUCK PARTS\n12/01/2026\nK060841 Belt, serpentine 24.50\nHose clamp 3.75\nTax 1.75\nTotal 30.00", "phone", "h")
        val lines = ReceiptParser.decode(r.lines)
        assertEquals(belt.id, lines[0].itemId)
        assertEquals("Belt, serpentine and Hose clamp", r.memo)
        r.assetId = truck.id
        r.lines = ReceiptParser.encode(listOf(lines[0].copy(poNumber = "77", assetId = van.id), lines[1]))
        val s = books.splits(books.approve(r).id)
        assertEquals(listOf(van.id, truck.id, truck.id), s.map { it.assetId })
        assertEquals(listOf("K060841" to "77", "" to "", "" to ""), s.map { it.partNumber to it.poNumber })
        assertEquals("Sales tax" to 175L, s[2].description to s[2].amountCents)
        assertEquals(1000, books.stock(company)[belt.id])
    }

    @Test
    fun returnedAndSoldThingsLeaveTheStock(): Unit = with(World()) {
        val nut = Tables.item.new(company) { name = "Wing nut"; costPrice = 5 }.also { store.save(it) }
        books.approve(books.suggest(company, "BOLT BARN\n12/01/2026\nREFUND\nWing nut -2.00\nTotal -2.00", "phone", "a"))
        assertEquals(-1000, books.stock(company)[nut.id])
        assertEquals(200, books.balances(company)[bank])
        assertEquals(5, store.get(Tables.item, nut.id)!!.costPrice)
        books.approve(books.suggest(company, "BOLT BARN\n12/02/2026\nWing nut 3.00\nTotal 3.00", "phone", "b").let { books.turn(it, "income") })
        assertEquals(-2000, books.stock(company)[nut.id])
    }
}
