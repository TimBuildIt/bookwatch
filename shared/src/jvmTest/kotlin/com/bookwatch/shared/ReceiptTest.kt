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
}
