package com.bookwatch.shared.domain

import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Item
import com.bookwatch.shared.schema.ItemVendor
import com.bookwatch.shared.schema.Party
import com.bookwatch.shared.schema.Receipt
import com.bookwatch.shared.schema.Txn
import com.bookwatch.shared.schema.TxnType

/** What the books already know. The app looks it up in its own database and the server in PostgreSQL. */
interface ReceiptFacts {
    val company: Company?
    /** Names of the people in the company; a check made out to one of them is money for us too. */
    val people: List<String>
    val parties: List<Party>
    val items: List<Item>
    val vendors: List<ItemVendor>
    fun lastTxn(partyId: String, type: String): Txn?
    /** Unpaid documents of a type, with what is still open on each. */
    fun open(type: String): List<Pair<Document, Long>>
}

/** Fills in a receipt from the text on it and from what is in the books. */
class Receipts(private val facts: ReceiptFacts, private val today: String) {
    private val us = listOfNotNull(facts.company?.name) + facts.people

    fun fill(r: Receipt, text: String) {
        val guess = guess(text)
        r.kind = guess.kind
        r.date = guess.date
        r.totalCents = guess.totalCents
        r.taxCents = guess.taxCents
        r.checkNumber = guess.checkNumber
        r.theirNumber = guess.theirNumber
        r.poNumber = guess.poNumber
        r.memo = guess.memo.ifEmpty { ReceiptParser.summary(guess.lines.map { it.description to it.amountCents }) }
        r.rawText = text.take(20_000)
        r.lines = ReceiptParser.encode(guess.lines)
        turn(r, guess.direction.ifEmpty { likely(guess) }, guess)
        r.lines = ReceiptParser.encode(guess.lines.map { it.copy(itemId = item(r.partyId, it)) })
    }

    private fun guess(text: String) = ReceiptParser.parse(text, facts.parties.filter { it.isSupplier && !it.archived }.map { it.name }, today, us)

    /** A check that doesn't name us in a readable way: someone who only ever is a customer or a supplier settles it. */
    private fun likely(g: ReceiptGuess): String {
        val payer = party(g.payer); val payee = party(g.payee)
        return when {
            payer != null && payer.isCustomer && !payer.isSupplier -> TxnType.INCOME
            payee != null && payee.isSupplier && !payee.isCustomer -> TxnType.EXPENSE
            else -> ""
        }
    }

    /** Sets which way the money went and what depends on it: who the other side is, the category and the invoice it pays. */
    fun turn(r: Receipt, direction: String, guess: ReceiptGuess = guess(r.rawText)) {
        val income = direction == TxnType.INCOME
        r.direction = direction
        val name = if (guess.kind != ReceiptKind.CHECK) guess.vendor else if (income) guess.payer else if (direction == TxnType.EXPENSE) guess.payee else guess.vendor
        if (name.isNotBlank()) r.vendorName = ReceiptParser.proper(name)
        val party = party(r.vendorName) ?: owing(r, direction)
        r.partyId = party?.id
        val last = party?.let { p -> if (direction.isEmpty()) null else facts.lastTxn(p.id, direction) }
        r.categoryId = last?.categoryId ?: if (income) null else party?.categoryId
        r.accountId = (if (guess.kind == ReceiptKind.CHECK || income) null else last?.accountId) ?: facts.company?.moneyAccountId
        r.documentId = if (direction.isEmpty() || r.totalCents <= 0) null else pays(r, if (income) DocType.INVOICE else DocType.BILL)
    }

    /** "Maria Garcia" pays exactly what the "Garcia Family" owes: a check from an unknown name with a name in common with one open invoice. */
    private fun owing(r: Receipt, direction: String): Party? {
        if (direction != TxnType.INCOME || r.kind != ReceiptKind.CHECK || r.totalCents <= 0) return null
        val name = words(r.vendorName).filter { it.length > 3 }
        val owe = facts.open(DocType.INVOICE).filter { it.second == r.totalCents }.mapNotNull { it.first.partyId }.toSet()
        return facts.parties.filter { p -> p.id in owe && !p.archived && words(p.name).any { it in name } }.singleOrNull()
    }

    /** The unpaid invoice this settles: the one it names, or the only one of theirs that comes to exactly this much. */
    private fun pays(r: Receipt, type: String): String? {
        val open = facts.open(type)
        val text = " " + r.rawText.lowercase().replace(Regex("[^a-z0-9-]+"), " ") + " "
        fun named(n: String) = n.count(Char::isDigit) >= 3 && " ${n.lowercase()} " in text
        val mine = open.filter { (d, _) -> r.partyId != null && d.partyId == r.partyId }
        return (mine.filter { (d, _) -> named(d.number) || named(d.theirNumber) }.singleOrNull() ?: mine.filter { it.second == r.totalCents }.singleOrNull()
            ?: open.filter { (d, left) -> type == DocType.INVOICE && r.partyId == null && named(d.number) && left == r.totalCents }.singleOrNull())?.first?.id
    }

    private fun party(name: String): Party? {
        if (name.isBlank()) return null
        val here = facts.parties.filter { !it.archived }
        return here.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: here.filter { ReceiptParser.sameName(it.name, name) }.singleOrNull()
    }

    /** The inventory item a line is about: by the supplier's number, our own number or barcode, then by name. */
    fun item(partyId: String?, l: ReceiptLine): String? {
        fun code(s: String) = s.uppercase().filter(Char::isLetterOrDigit)
        val here = facts.items.filter { !it.archived }
        val part = code(l.partNumber)
        if (part.length >= 3) {
            val known = facts.vendors.filter { code(it.partNumber) == part }
            (known.firstOrNull { it.partyId == partyId } ?: known.distinctBy { it.itemId }.singleOrNull())?.let { return it.itemId }
            here.filter { code(it.partNumber) == part || code(it.barcode) == part }.singleOrNull()?.let { return it.id }
        }
        here.firstOrNull { it.name.equals(l.description, ignoreCase = true) || "${it.name} ${it.size}".trim().equals(l.description, ignoreCase = true) }?.let { return it.id }
        // Every word of the item's name and size is on the receipt, and no other item fits as well.
        val words = words(l.description)
        val fits = here.map { it to words(it.name + " " + it.size) }.filter { (_, w) -> w.size >= 2 && words.containsAll(w) }
        val best = fits.maxOfOrNull { it.second.size } ?: return null
        return fits.filter { it.second.size == best }.singleOrNull()?.first?.id
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9/.]+")).map { it.trim('.', '/') }.filter { it.isNotEmpty() }.map { if (it.length > 3) it.removeSuffix("s") else it }.toSet()
}
