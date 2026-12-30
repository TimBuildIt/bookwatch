package com.bookwatch.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.shared.access.Role
import com.bookwatch.shared.domain.Books as PhoneBooks
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.store.Connection
import com.bookwatch.shared.store.Link
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.link
import com.bookwatch.shared.store.saveConnection
import com.bookwatch.shared.store.saveLink
import com.bookwatch.shared.sync.Api
import com.bookwatch.shared.sync.FileVault
import com.bookwatch.shared.sync.Invite
import com.bookwatch.shared.sync.InviteRequest
import com.bookwatch.shared.sync.JoinRequest
import com.bookwatch.shared.sync.KeepRules
import com.bookwatch.shared.sync.LoginRequest
import com.bookwatch.shared.sync.NewCompany
import com.bookwatch.shared.sync.PushRequest
import com.bookwatch.shared.sync.PushResponse
import com.bookwatch.shared.sync.PushRow
import com.bookwatch.shared.sync.ServerException
import com.bookwatch.shared.sync.Session
import com.bookwatch.shared.sync.SetupRequest
import com.bookwatch.shared.sync.Sync
import com.bookwatch.shared.sync.addFile
import com.bookwatch.shared.sync.saveKeepRules
import com.bookwatch.shared.sync.toJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilesTest : Bench() {
    @Test
    fun picturesAreStoredWholeAndOnlyShownToThoseAllowed() = runBlocking {
        val shop = Shop()
        val a = shop.owner
        val picture = ByteArray(100_000) { it.toByte() }
        val r = a.books.suggest(shop.company, "Sheetz\n${todayIso()}\nTotal 5.00", "phone", "h")
        val file = Tables.attachment.new(shop.company) { ownerTable = "receipt"; ownerId = r.id; name = "r.jpg"; sha256 = Auth.sha(picture); size = picture.size.toLong(); date = todayIso() }
        a.store.save(r, file)
        a.store.addFile(a, shop.company, file.id, picture)
        a.sync(shop.company)
        val b = shop.ownerPhone()
        assertContentEquals(picture, b.sync.open(shop.company, file.id))
        val (_, s) = shop.hire("eddie", Role.TimeOnly.access)
        assertEquals(404, assertFailsWith<ServerException> { Api(http, a.url, s.token).download("/companies/${shop.company}/files/${file.id}") }.status)
        assertEquals(401, assertFailsWith<ServerException> { Api(http, a.url, "nonsense").download("/companies/${shop.company}/files/${file.id}") }.status)
        // Approving moves the picture to the transaction, on every phone.
        val t = b.books.approve(b.store.get(Tables.receipt, r.id)!!)
        b.sync(shop.company); a.sync(shop.company)
        assertEquals(t.id, a.store.get(Tables.attachment, file.id)!!.ownerId)
        // Damaged on the way: refused, not stored.
        val broken = Tables.attachment.new(shop.company) { ownerTable = "txn"; ownerId = t.id; name = "x"; sha256 = Auth.sha("other") }
        a.store.save(broken); a.sync(shop.company)
        assertEquals(422, assertFailsWith<ServerException> { a.api(shop.session).upload("/companies/${shop.company}/files/${broken.id}", picture) }.status)
    }

    /** The server guesses the same as the app does from the same text. */
    @Test
    fun aCheckInTheFolderIsMoneyIn() {
        val shop = Shop()
        val a = shop.owner
        val maria = Tables.party.new(shop.company) { name = "Garcia Family" }
        a.store.save(maria, a.store.get(Tables.company, shop.company)!!.apply { name = "Olive's Carpentry" })
        val inv = a.documents.new(shop.company, DocType.INVOICE) { partyId = maria.id; status = "sent" }
        a.documents.save(inv, listOf(Tables.line.new(shop.company) { description = "Shelves"; unitPrice = 12_500_000; recalculate() }))
        a.sync(shop.company)
        val text = listOf("MARIA GARCIA 1187", "12/14/2026", "PAY TO THE ORDER OF Olives Carpentry $ 1,250.00", "One thousand two hundred fifty and 00/100 DOLLARS", "021000021 000123456789 1187")
        val pdf = File(File(shop.server.first.inboxFolder(), "Olives Carpentry").apply { mkdirs() }, "check.pdf")
        org.apache.pdfbox.pdmodel.PDDocument().use { d ->
            val page = org.apache.pdfbox.pdmodel.PDPage().also(d::addPage)
            org.apache.pdfbox.pdmodel.PDPageContentStream(d, page).use { s ->
                s.beginText(); s.setFont(org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12f); s.newLineAtOffset(50f, 700f); s.setLeading(16f)
                text.forEach { s.showText(it); s.newLine() }; s.endText()
            }
            d.save(pdf)
        }
        repeat(3) { shop.server.first.inbox.scan() }
        a.sync(shop.company)
        val r = a.store.list(Tables.receipt).single()
        assertEquals(listOf("check", "income", maria.id, inv.id, "1187", 125_000L), listOf(r.kind, r.direction, r.partyId, r.documentId, r.checkNumber, r.totalCents))
        a.books.approve(r); a.sync(shop.company)
        assertEquals("paid", shop.ownerPhone().store.get(Tables.document, inv.id)!!.status)
    }

    @Test
    fun receiptsInTheFolderWaitForApproval() {
        val shop = Shop()
        val folder = File(shop.server.first.inboxFolder(), "Shop").apply { mkdirs() }
        val pdf = File(folder, "lumber.pdf")
        org.apache.pdfbox.pdmodel.PDDocument().use { d ->
            val page = org.apache.pdfbox.pdmodel.PDPage().also(d::addPage)
            org.apache.pdfbox.pdmodel.PDPageContentStream(d, page).use { s ->
                s.beginText(); s.setFont(org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12f); s.newLineAtOffset(50f, 700f); s.setLeading(16f)
                listOf("COUNTY LUMBER", "03/04/2026", "2X4X8 STUD   3 @ 4.98   14.94", "Sales tax 0.90", "TOTAL 15.84").forEach { s.showText(it); s.newLine() }
                s.endText()
            }
            d.save(pdf)
        }
        repeat(3) { shop.server.first.inbox.scan() }
        pdf.copyTo(File(folder, "same again.pdf"))
        repeat(2) { shop.server.first.inbox.scan() }
        shop.owner.sync(shop.company)
        val r = shop.owner.store.list(Tables.receipt).single()
        assertEquals(listOf("County Lumber", "2026-03-04", 1584L, 90L, "review"), listOf(r.vendorName, r.date, r.totalCents, r.taxCents, r.status))
        assertTrue(pdf.exists())
        assertNotNull(runBlocking { shop.owner.sync.open(shop.company, shop.owner.store.list(Tables.attachment).single().id) })
    }

}
