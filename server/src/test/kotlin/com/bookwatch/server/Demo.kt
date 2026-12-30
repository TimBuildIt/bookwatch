package com.bookwatch.server

import com.bookwatch.shared.domain.Billing
import com.bookwatch.shared.domain.LaborLines
import com.bookwatch.shared.domain.addDays
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.LinkRequest
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.addFile
import com.bookwatch.shared.time.Periods
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * A server full of made-up data to try the pages and the app on: `./gradlew :server:demo`, then http://localhost:8099,
 * user "owner", password "correct horse". A second server on 8098 is linked to it. Nothing is kept after it stops.
 */
object Demo : Bench() {
    @JvmStatic fun main(args: Array<String>) {
        val shop = Shop(8099)
        fill(shop)
        val boss = Shop(8098)
        val theirs = boss.owner.store.get(Tables.company, boss.company)!!.apply { name = "Boss & Sons" }
        boss.owner.store.save(theirs)
        boss.owner.sync(boss.company)
        val invite = runBlocking { boss.owner.api(boss.session).post("/companies/${boss.company}/invites", com.bookwatch.shared.sync.InviteRequest.serializer(), com.bookwatch.shared.sync.InviteRequest("Olive", "time=own"), com.bookwatch.shared.sync.Invite.serializer()) }
        runBlocking { shop.owner.api(shop.session).post("/links", LinkRequest.serializer(), LinkRequest(boss.owner.url, "olive", "correct horse", invite.code), Session.serializer()) }
        println("Demo ready: ${shop.owner.url}")
        Thread.currentThread().join()
    }

    private fun at(day: String, hour: Int, minute: Int = 0) = LocalDateTime(LocalDate.parse(day), LocalTime(hour, minute)).toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

    private fun fill(shop: Shop) {
        val p = shop.owner; val s = p.store; val c = shop.company; val today = todayIso()
        s.save(s.get(Tables.company, c)!!.apply { name = "Olive's Carpentry"; address = "12 Mill Road\nSpringfield"; phone = "555 0100"; invoiceTerms = "Thank you! Please pay within 30 days." })
        val rate = s.of(Tables.rate, listOf(c)).firstOrNull() ?: Tables.rate.new(c) { name = "Standard" }
        s.save(rate.apply { hourlyCents = 6500 })
        val tax = Tables.taxRate.new(c) { name = "State"; percent = 6250 }; s.save(tax)
        s.save(s.get(Tables.company, c)!!.apply { rateId = rate.id; taxRateId = tax.id })
        val bank = s.of(Tables.moneyAccount, listOf(c)).firstOrNull() ?: Tables.moneyAccount.new(c) { name = "Checking" }
        s.save(bank.apply { openingCents = 850_000 })
        val card = Tables.moneyAccount.new(c) { name = "Visa"; kind = "card"; lastFour = "4242" }; s.save(card)
        s.save(s.get(Tables.company, c)!!.apply { moneyAccountId = bank.id })
        val (acme, garcia, hill) = listOf("Acme Offices", "Garcia Family", "Hill Street School").map { n -> Tables.party.new(c) { name = n; isCustomer = true; address = "1 $n Way\nSpringfield"; phone = "555 0199" }.also { s.save(it) } }
        val (lumber, shell, store) = listOf("Springfield Lumber", "Shell", "Hardware Depot").map { n -> Tables.party.new(c) { name = n; isSupplier = true }.also { s.save(it) } }
        val project = Tables.project.new(c) { name = "Office remodel"; partyId = acme.id; budgetCents = 1_500_000 }; s.save(project)
        val stud = Tables.item.new(c) { name = "Stud"; size = "2x4x8"; unit = "ea"; category = "Lumber"; costPrice = 34_800; markupPercent = 25_000; minQty = 20_000 }
        val screws = Tables.item.new(c) { name = "Deck screws"; size = "3 in"; unit = "box"; category = "Fasteners"; costPrice = 89_900; sellPrice = 129_900; partNumber = "DS-3" }
        s.save(stud, screws)
        s.save(Tables.itemVendor.new(c) { itemId = stud.id; partyId = lumber.id; partNumber = "SL-248"; price = 34_800; lastOn = today })
        val cats = s.of(Tables.category, listOf(c), "income = 0")
        fun order(party: String, title: String, project: String? = null) = p.documents.new(c, DocType.WORK_ORDER) { partyId = party; this.title = title; projectId = project }.also { d ->
            p.documents.save(d, listOf(Tables.line.new(c) { kind = "item"; itemId = stud.id; description = "Stud, 2x4x8"; qty = 24_000; unit = "ea"; unitPrice = 34_800; markupPercent = 25_000; taxable = true; recalculate() }, Tables.line.new(c) { description = "Disposal"; unitPrice = 750_000; recalculate() }))
        }
        val jobs = listOf(order(acme.id, "Conference room walls", project.id), order(garcia.id, "Kitchen shelves"), order(hill.id, "Repair gym doors"))
        val parts = listOf("Electrical", "Mechanical").map { p.documents.addTask(jobs[0], it) }
        p.documents.lines(jobs[0].id).first().let { l -> l.taskId = parts[0].id; s.save(l) }
        for (back in 1..60) {
            val d = addDays(today, -back)
            if (LocalDate.parse(d).dayOfWeek.ordinal >= 5) continue
            val e = Tables.timeEntry.new(c) { memberId = s.link(c)!!.memberId; startAt = at(d, 8); endAt = at(d, 12 + back % 5, 30); note = listOf("Framing", "Drywall", "Trim", "Painting")[back % 4] }
            val job = jobs[(back / 7) % 3]
            p.time.assign(e, job.partyId, job.id, job.projectId, taskId = parts.getOrNull(back % 3)?.id); p.time.save(e)
        }
        val billing = Billing(s, p.documents, p.time)
        val draft = billing.draft(c, null, listOf(jobs[1]), null, LaborLines.PerDay, 0, Periods(TimeZone.currentSystemDefault()))
        billing.commit(draft, draft.document.apply { status = "sent" }, draft.lines, true)
        p.documents.savePayment(draft.document, p.documents.newPayment(draft.document).apply { amountCents = 100_000; method = "Check"; checkNumber = "1187" })
        for (m in 1..11) {
            val d = addDays(today, -m * 29)
            p.books.save(Tables.txn.new(c) { type = "income"; date = d; partyId = listOf(acme, garcia, hill)[m % 3].id; accountId = bank.id; amountCents = 380_000L + m * 37_100 % 290_000 }, emptyList())
            listOf(lumber to 61_250L, store to 18_437L, shell to 9_120L).forEachIndexed { i, (who, cents) -> p.books.save(Tables.txn.new(c) { type = "expense"; date = addDays(d, i); partyId = who.id; accountId = card.id; amountCents = cents * (m % 4 + 1); categoryId = cats.getOrNull((i * 3 + m % 2) % cats.size)?.id }, emptyList()) }
        }
        p.books.save(Tables.txn.new(c) { type = "transfer"; date = today; accountId = bank.id; toAccountId = card.id; amountCents = 150_000 }, emptyList())
        val truck = Tables.asset.new(c) { name = "Work truck"; make = "Ford"; model = "F-150"; this.year = "2019"; plate = "ABC 123"; meterUnit = "mi" }; s.save(truck)
        for (i in 6 downTo 0) p.books.saveEvent(Tables.assetEvent.new(c) { assetId = truck.id; kind = "fuel"; date = addDays(today, -i * 9 - 1); meter = 612_000L + (6 - i) * 3_140; qty = 17_250L + i * 130; costCents = 5_960L + i * 41; partyId = shell.id }, card.id, true)
        s.save(Tables.servicePlan.new(c) { assetId = truck.id; name = "Oil change"; everyMeter = 50_000; everyMonths = 6; lastOn = addDays(today, -190); lastMeter = 580_000 })
        p.books.saveEvent(Tables.assetEvent.new(c) { assetId = truck.id; kind = "inspection"; date = addDays(today, -350); expiresOn = addDays(today, 15); costCents = 4_000 }, bank.id, true)
        val pickup = Tables.asset.new(c) { name = "Garcia's F-150"; partyId = garcia.id; make = "Ford"; model = "F-150"; this.year = "2016"; plate = "GRC 77"; serial = "1FTEW1EP5GFA00001"; meterUnit = "mi" }; s.save(pickup)
        val repair = p.documents.new(c, DocType.INVOICE) { partyId = garcia.id; assetId = pickup.id; meter = 884_120; poNumber = "G-19"; status = "sent"; date = addDays(today, -6) }
        p.documents.save(repair, listOf(Tables.line.new(c) { description = "Alternator"; partNumber = "FL3Z-10346-A"; unitPrice = 1_799_800; recalculate() }, Tables.line.new(c) { kind = "labor"; description = "Labor"; unit = "hr"; qty = 1500; unitPrice = 650_000; recalculate() }))
        val check = "MARIA GARCIA                    1187\n14 Oak Lane      DATE $today\nPAY TO THE\nORDER OF  Olives Carpentry   $ 277.48\nTwo hundred seventy seven and 48/100 DOLLARS\nFIRST NATIONAL BANK\nMEMO truck repair\n021000021 000123456789 1187"
        val ebay = "eBay\nOrder number: 12-34567-89012\n$today\nOEM Ford F-150 Alternator 2015-2018\nItem number: 144455566677\nQuantity: 1\nUS $89.99\nBrake pads front ceramic set\nItem number: 155566677788\nQuantity: 2\nUS $60.00\nSubtotal US $149.99\nShipping US $10.00\nOrder total US $159.99"
        paper(shop, "check", check); paper(shop, "ebay", ebay)
        paper(shop, "unclear", "J SMITH 88\nPAY TO THE ORDER OF Q Zzz 40.00\n$today\nForty and 00/100 dollars")
        paper(shop, "receipt", "HARDWARE DEPOT\n400 Main St\n$today 10:32\nDECK SCREWS 3IN 2 @ 8.99 17.98\nPAINT ROLLER 6.49\nSUBTOTAL 24.47\nTAX 1.53\nTOTAL 26.00\nVISA 4242")
        s.saveLink(s.link(c)!!)
        p.sync(c)
    }

    private fun paper(shop: Shop, name: String, text: String) {
        val p = shop.owner; val s = p.store; val c = shop.company
        val receipt = p.books.suggest(c, text, "inbox", name).also { s.save(it) }
        val img = BufferedImage(520, 60 + 40 * text.lines().size, BufferedImage.TYPE_INT_RGB).also { g -> g.createGraphics().run { color = Color.WHITE; fillRect(0, 0, 520, 60 + 40 * text.lines().size); color = Color.BLACK; font = Font(Font.MONOSPACED, Font.PLAIN, 17); text.lines().forEachIndexed { i, l -> drawString(l, 24, 50 + i * 40) } } }
        val bytes = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        val file = Tables.attachment.new(c) { ownerTable = "receipt"; ownerId = receipt.id; this.name = "$name.png"; mime = "image/png"; size = bytes.size.toLong(); sha256 = Auth.sha(bytes); date = todayIso() }
        s.save(file)
        runBlocking { s.addFile(p, c, file.id, bytes) }
    }
}
