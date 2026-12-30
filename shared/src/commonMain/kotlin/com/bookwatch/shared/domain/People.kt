package com.bookwatch.shared.domain

import com.bookwatch.shared.access.Values
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Party
import com.bookwatch.shared.schema.TxnType

/** Customers and suppliers are the same kind of record. What is done with someone decides which of the two they are. */
object People {
    const val CUSTOMER = "is_customer"
    const val SUPPLIER = "is_supplier"

    /**
     * The box that saving this row ticks on its party ([Values] "party_id"), or null. The device and the server both use
     * it, so it also works for people who may not change contacts themselves. [document] finds the document a payment is for.
     */
    fun role(table: String, row: Values, document: (id: String) -> Values?): String? {
        if (row["deleted_at"] != null || row["party_id"] == null) return null
        return when (table) {
            "document" -> if (row["type"] in DocType.SALES) CUSTOMER else SUPPLIER
            // Paying a refund on an invoice doesn't make a customer a supplier.
            "txn" -> when ((row["document_id"] as? String)?.let(document)?.get("type")) {
                DocType.INVOICE -> CUSTOMER
                DocType.BILL -> SUPPLIER
                else -> when (row["type"]) { TxnType.INCOME -> CUSTOMER; TxnType.EXPENSE -> SUPPLIER; else -> null }
            }
            "time_entry", "project", "asset" -> CUSTOMER
            "item_vendor", "asset_event" -> SUPPLIER
            else -> null
        }
    }

    /** One or more contacts as a vCard 3.0 file, which phones, Outlook, Apple and Google all read. */
    fun vcards(people: List<Party>): String = people.joinToString("") { p ->
        val lines = ArrayList<String>()
        lines += "BEGIN:VCARD"
        lines += "VERSION:3.0"
        val person = p.contact.trim()
        val name = person.ifEmpty { p.name.trim() }
        val words = name.split(' ').filter { it.isNotEmpty() }
        // A business without a contact person is only a company name, not a first and last name.
        lines += if (person.isEmpty()) "N:${escape(name)};;;;" else "N:${escape(words.last())};${escape(words.dropLast(1).joinToString(" "))};;;"
        lines += "FN:" + escape(name)
        if (person.isNotEmpty()) lines += "ORG:" + escape(p.name.trim())
        several(p.phone).forEach { lines += "TEL;TYPE=VOICE:" + escape(it) }
        several(p.email).forEach { lines += "EMAIL;TYPE=INTERNET:" + escape(it) }
        if (p.website.isNotBlank()) lines += "URL:" + escape(p.website.trim())
        if (p.address.isNotBlank()) lines += "ADR;TYPE=WORK:" + address(p.address)
        lines += "UID:" + p.id
        lines += "END:VCARD"
        lines.joinToString("") { fold(it) + "\r\n" }
    }

    fun fileName(people: List<Party>): String = (people.singleOrNull()?.name?.replace(Regex("[^\\p{L}\\p{N} ._-]"), "")?.trim()?.ifEmpty { null } ?: if (people.size == 1) "contact" else "contacts") + ".vcf"

    private fun several(text: String) = text.split('\n', ';').map { it.trim() }.filter { it.isNotEmpty() }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\r\n", "\n").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")

    /** "12 Mill Road / Springfield, IL 62704" in its parts; what can't be told apart stays together as the street. */
    private fun address(text: String): String {
        val rows = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val city = rows.lastOrNull()?.let { Regex("""^(.+?),?\s+([A-Z]{2})\s+(\d{5}(?:-\d{4})?)$""").find(it) }
        val parts = if (city == null || rows.size < 2) listOf("", "", rows.joinToString("\n"), "", "", "", "")
        else listOf("", "", rows.dropLast(1).joinToString("\n"), city.groupValues[1].trimEnd(','), city.groupValues[2], city.groupValues[3], "")
        return parts.joinToString(";") { escape(it) }
    }

    /** Lines longer than 75 bytes continue on the next one after a space; never inside a letter. */
    private fun fold(line: String): String {
        if (line.encodeToByteArray().size <= 75) return line
        val out = StringBuilder(); var used = 0; var i = 0
        while (i < line.length) {
            val n = if (line[i].isHighSurrogate() && i + 1 < line.length) 2 else 1
            val part = line.substring(i, i + n); val size = part.encodeToByteArray().size
            if (used + size > 74) { out.append("\r\n "); used = 1 }
            out.append(part); used += size; i += n
        }
        return out.toString()
    }
}
