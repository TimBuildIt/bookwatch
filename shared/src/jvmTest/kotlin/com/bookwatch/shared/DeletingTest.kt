package com.bookwatch.shared

import com.bookwatch.shared.domain.Deleting
import com.bookwatch.shared.schema.Tables
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DeletingTest {
    /** Every kind that names where it is used has those columns, and one in use doesn't keep the others from going. */
    @Test
    fun whatIsInUseStays(): Unit = with(World()) {
        val deleting = Deleting(store, documents, books, time)
        val used = Tables.party.new(company) { name = "Used" }; val free = Tables.party.new(company) { name = "Free" }
        store.save(used, free)
        store.save(Tables.asset.new(company) { name = "Truck"; partyId = used.id })
        assertEquals(1, deleting.all(listOf(used, free)).size)
        assertNotNull(store.get(Tables.party, used.id)?.takeIf { it.deletedAt == null })
        assertNull(store.list(Tables.party, "id = ?", listOf(free.id)).firstOrNull())
        val rest = listOf(Tables.rate.new(company) { name = "R" }, Tables.taxRate.new(company) { name = "T" }, Tables.item.new(company) { name = "I" }, Tables.asset.new(company) { name = "A" }, Tables.project.new(company) { name = "P" }, Tables.category.new(company) { name = "C" }, Tables.moneyAccount.new(company) { name = "M" })
        rest.forEach { store.save(it) }
        assertEquals(emptyList(), deleting.all(rest))
    }
}
