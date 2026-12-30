package com.bookwatch.app

import com.bookwatch.shared.money.formatDecimal
import com.bookwatch.shared.schema.Asset
import com.bookwatch.shared.domain.about
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.bookwatch.app.ui.Fmt
import com.bookwatch.shared.domain.DocKind
import com.bookwatch.shared.domain.totalsOf
import com.bookwatch.shared.money.formatMoney
import com.bookwatch.shared.money.formatPercent
import com.bookwatch.shared.money.formatPrice
import com.bookwatch.shared.money.formatQty
import com.bookwatch.shared.money.roundDiv
import com.bookwatch.shared.schema.Company
import com.bookwatch.shared.schema.DocType
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.Party
import com.bookwatch.shared.schema.Task
import com.bookwatch.shared.domain.byTask
import kotlinx.datetime.LocalDate
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream

/** Draws a quote, work order, invoice or purchase order on US Letter pages. */
class Paper(private val company: Company, private val doc: Document, private val lines: List<Line>, private val assets: Map<String, Asset>, private val party: Party?, private val paid: Long, private val logo: Bitmap?, private val tasks: List<Task> = emptyList()) {
    private val pdf = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var number = 0
    private var y = 0f
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f; color = Color.BLACK }
    private val bold = TextPaint(text).apply { typeface = Typeface.DEFAULT_BOLD }
    private val dim = TextPaint(text).apply { color = 0xFF555555.toInt(); textSize = 9f }
    private val rule = Paint().apply { color = 0xFFBBBBBB.toInt(); strokeWidth = 0.7f }
    private val c: Canvas get() = page!!.canvas

    private fun newPage() {
        page?.let { finish(it) }
        number++
        page = pdf.startPage(PdfDocument.PageInfo.Builder(W, H, number).create())
        y = M
    }
    private fun finish(p: PdfDocument.Page) {
        p.canvas.drawText("${doc.number} · page $number", M, H - 24f, dim)
        pdf.finishPage(p)
    }
    private fun room(height: Float) { if (y + height > H - 48) newPage() }

    private fun block(s: String, x: Float, width: Float, paint: TextPaint = text, right: Boolean = false): Float {
        if (s.isBlank()) return 0f
        val l = StaticLayout.Builder.obtain(s, 0, s.length, paint, width.toInt()).setAlignment(if (right) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL).build()
        c.save(); c.translate(x, y); l.draw(c); c.restore()
        return l.height.toFloat()
    }

    fun bytes(): ByteArray {
        val kind = DocKind.of(doc.type)
        val priced = doc.type != DocType.WORK_ORDER || lines.any { it.unitPrice != 0L }
        fun money(v: Long) = formatMoney(v, company.currency)
        fun day(iso: String?) = iso?.let { Fmt.date(LocalDate.parse(it)) }.orEmpty()
        newPage()
        val top = y
        if (logo != null) {
            val s = minOf(130f / logo.width, 60f / logo.height)
            c.drawBitmap(logo, null, RectF(M, y, M + logo.width * s, y + logo.height * s), Paint(Paint.FILTER_BITMAP_FLAG))
            y += logo.height * s + 6
        }
        y += block(company.name, M, 280f, TextPaint(bold).apply { textSize = 13f })
        y += block(listOf(company.address, company.phone, company.email).filter { it.isNotBlank() }.joinToString("\n"), M, 280f)
        val left = y
        y = top
        y += block(kind.label, W - M - 220, 220f, TextPaint(bold).apply { textSize = 22f }, true)
        y += block(listOf(doc.number, day(doc.date), if (doc.dueOn != null) "Due ${day(doc.dueOn)}" else "").filter { it.isNotBlank() }.joinToString("\n"), W - M - 220, 220f, text, true)
        y = maxOf(y, left) + 20

        val start = y
        y += block(party?.name.orEmpty(), M, 250f, bold)
        y += block(listOf(party?.contact, party?.address).filter { !it.isNullOrBlank() }.joinToString("\n"), M, 250f)
        val after = y
        if (doc.siteAddress.isNotBlank()) { y = start; y += block("Job", M + 280, 230f, bold); y += block(doc.siteAddress, M + 280, 230f) }
        y = maxOf(y, after) + 16
        val about = listOfNotNull(doc.poNumber.takeIf { it.isNotBlank() }?.let { "PO $it" }, assets[doc.assetId]?.about(), doc.meter?.let { "${formatDecimal(it, 1, 0)} ${doc.meterUnit}" }).joinToString(" · ")
        if (about.isNotEmpty()) y += block(about, M, W - 2 * M) + 6
        if (doc.title.isNotBlank()) y += block(doc.title, M, W - 2 * M, TextPaint(bold).apply { textSize = 12f }) + 4
        if (doc.description.isNotBlank()) y += block(doc.description, M, W - 2 * M) + 8

        val dated = lines.any { it.date != null }
        val x0 = if (dated) M + 66 else M
        val wide = (if (priced) W - M - 230 else W - M - 80) - x0
        fun heads() {
            if (dated) block("Date", M, 64f, dim)
            block("Description", x0, wide, dim)
            block("Quantity", if (priced) W - M - 225 else W - M - 75, 70f, dim, true)
            if (priced) { block("Price", W - M - 150, 70f, dim, true); block("Amount", W - M - 75, 75f, dim, true) }
            y += 14; c.drawLine(M, y, W - M, y, rule); y += 5
        }
        heads()
        val groups = lines.byTask(tasks)
        groups.forEach { (task, inside) ->
        // Each task has its name above it and what it comes to.
        if (groups.any { it.first != null }) {
            val before = number
            room(40f)
            if (number != before) heads()
            y += 4; block(task?.name ?: "Other", M, 300f, bold)
            if (priced) block(money(inside.sumOf { it.amountCents }), W - M - 75, 75f, bold, true)
            y += 14; c.drawLine(M, y, W - M, y, rule); y += 4
        }
        inside.forEach { l ->
            val words = listOf(l.description, l.about(assets[l.assetId]?.about(serial = false))).filter { it.isNotEmpty() }.joinToString("\n")
            val h = StaticLayout.Builder.obtain(words, 0, words.length, text, wide.toInt()).build().height
            val before = number
            room(h + 8f)
            if (number != before) heads()
            if (dated) block(l.date?.let { Fmt.dayShort(LocalDate.parse(it)).substringAfter(", ") }.orEmpty(), M, 64f)
            block("${formatQty(l.qty)} ${l.unit}".trim(), if (priced) W - M - 225 else W - M - 75, 70f, text, true)
            if (priced) {
                block(formatPrice(l.unitPrice + roundDiv(l.unitPrice * l.markupPercent, 100_000), company.currency), W - M - 150, 70f, text, true)
                block(money(l.amountCents), W - M - 75, 75f, text, true)
            }
            y += maxOf(block(words, x0, wide), 12f) + 4
            c.drawLine(M, y, W - M, y, rule); y += 4
        }
        }
        if (priced) {
            val t = totalsOf(lines, doc.taxPercent, doc.discountCents)
            val rows = buildList {
                add("Subtotal" to money(t.subtotal))
                if (t.discount != 0L) add("Discount" to money(-t.discount))
                if (doc.taxPercent != 0L) add("Tax ${formatPercent(doc.taxPercent)}" to money(t.tax))
                add("Total" to money(t.total))
                if (paid != 0L) { add((if (paid < 0) "Paid back or used" else "Paid") to money(-paid)); add(if (t.total < paid) "Credit" to money(paid - t.total) else "Balance due" to money(t.total - paid)) }
            }
            room(rows.size * 16f + 10); y += 8
            rows.forEach { (a, b) ->
                val p = if (a == "Total" || a == "Balance due" || a == "Credit") TextPaint(bold).apply { textSize = 11f } else text
                block(a, W - M - 220, 120f, p); block(b, W - M - 100, 100f, p, true); y += 16
            }
        }
        if (doc.terms.isNotBlank()) { room(50f); y += 14; block(doc.terms, M, W - 2 * M) }
        finish(page!!)
        return ByteArrayOutputStream().also { pdf.writeTo(it); pdf.close() }.toByteArray()
    }

    companion object {
        private const val W = 612
        private const val H = 792
        private const val M = 42f

        fun print(context: Context, name: String, bytes: ByteArray) {
            context.getSystemService(PrintManager::class.java).print(name, object : PrintDocumentAdapter() {
                override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) =
                    callback.onLayoutFinished(PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), false)
                override fun onWrite(pages: Array<out PageRange>?, to: ParcelFileDescriptor, cancel: CancellationSignal?, callback: WriteResultCallback) {
                    try { FileOutputStream(to.fileDescriptor).use { it.write(bytes) }; callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) } catch (e: java.io.IOException) { callback.onWriteFailed(e.message) }
                }
            }, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.NA_LETTER).build())
        }
    }
}
