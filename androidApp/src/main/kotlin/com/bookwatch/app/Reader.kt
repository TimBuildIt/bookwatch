package com.bookwatch.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.schema.Attachment
import com.bookwatch.shared.schema.Receipt
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.link
import com.bookwatch.shared.sync.addFile
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Files coming into the app: pictures kept with something, and receipts, which are also read. Reading happens on the phone. */
class Reader(private val core: Core) {
    private val resolver get() = core.app.contentResolver
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    class Incoming(val name: String, val mime: String, val bytes: ByteArray)

    fun load(uri: Uri): Incoming {
        val mime = resolver.getType(uri) ?: when (uri.toString().substringAfterLast('.').lowercase()) { "pdf" -> "application/pdf"; "png" -> "image/png"; else -> "image/jpeg" }
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        if (uri.scheme == "content") runCatching { resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null) }.getOrNull()?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) require(c.getLong(1) <= MAX) { "$name is bigger than ${MAX / 1_000_000} MB." }
            }
        }
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream(); val b = ByteArray(65_536)
            while (true) { val n = input.read(b); if (n < 0) break; out.write(b, 0, n); require(out.size() <= MAX) { "$name is bigger than ${MAX / 1_000_000} MB." } }
            out.toByteArray()
        } ?: throw java.io.IOException("$name can't be opened.")
        return if (mime.startsWith("image/")) shrink(name, bytes) ?: Incoming(name, mime, bytes) else Incoming(name, mime, bytes)
    }

    /** Camera pictures are far larger than anyone needs for a receipt or a truck: 2200 pixels stays sharp at a tenth of the size. */
    private fun shrink(name: String, bytes: ByteArray): Incoming? {
        if (bytes.size < 700_000) return null
        val b = decode(bytes, 2200) ?: return null
        val out = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 86, it) }.toByteArray()
        return if (out.size < bytes.size) Incoming(name.substringBeforeLast('.') + ".jpg", "image/jpeg", out) else null
    }

    /** Keeps a file with [owner]. */
    suspend fun attach(file: Incoming, company: String, table: String, id: String, project: String?): Attachment {
        val a = Tables.attachment.new(company) {
            ownerTable = table; ownerId = id; name = file.name; mime = file.mime; size = file.bytes.size.toLong(); sha256 = hash(file.bytes); date = todayIso(); projectId = project
        }
        // The file first: a row without its file would be worse than a file without its row.
        core.store.addFile(core.vault, company, a.id, file.bytes)
        core.store.save(a)
        return a
    }

    /** Reads a receipt and puts it on the list to approve. Null when this file was added before. */
    suspend fun receipt(file: Incoming, company: String, source: String): Receipt? {
        val hash = hash(file.bytes)
        if (core.store.of(Tables.receipt, listOf(company), "file_hash = ?", listOf(hash)).isNotEmpty()) return null
        val text = runCatching { if (file.mime == "application/pdf") readPdf(file.bytes) else read(decode(file.bytes, 2200)!!) }.getOrDefault("")
        val r = core.books.suggest(company, text, source, hash).apply { memberId = core.store.link(company)?.memberId }
        core.store.save(r)
        attach(file, company, "receipt", r.id, null)
        return r
    }

    private suspend fun read(b: Bitmap): String = suspendCancellableCoroutine { c ->
        recognizer.process(InputImage.fromBitmap(b, 0)).addOnSuccessListener { t ->
            // The library groups text by columns; a receipt reads line by line, so prices belong next to their names.
            val pieces = t.textBlocks.flatMap { it.lines }.mapNotNull { l -> l.boundingBox?.let { it to l.text } }.sortedBy { it.first.centerY() }
            val rows = ArrayList<MutableList<Pair<android.graphics.Rect, String>>>()
            pieces.forEach { p ->
                val row = rows.lastOrNull()?.takeIf { r -> kotlin.math.abs(r.map { it.first.centerY() }.average() - p.first.centerY()) < p.first.height() * 0.6 }
                if (row != null) row += p else rows += mutableListOf(p)
            }
            c.resume(rows.joinToString("\n") { r -> r.sortedBy { it.first.left }.joinToString(" ") { it.second } })
        }.addOnFailureListener { c.resumeWithException(it) }
    }

    private suspend fun readPdf(bytes: ByteArray): String = pages(bytes, 3, 1700).map { read(it) }.joinToString("\n")

    /** The first pages of a PDF as pictures. */
    fun pages(bytes: ByteArray, max: Int, width: Int): List<Bitmap> {
        val f = File.createTempFile("pdf", null, core.app.cacheDir)
        try {
            f.writeBytes(bytes)
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { pdf ->
                    return (0 until minOf(pdf.pageCount, max)).map { i ->
                        pdf.openPage(i).use { p ->
                            Bitmap.createBitmap(width, (width.toLong() * p.height / p.width).toInt().coerceIn(1, width * 4), Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                        }
                    }
                }
            }
        } finally { f.delete() }
    }

    /** New files in the receipts folder picked in the settings. Returns how many were added. */
    suspend fun scanFolder(): Int {
        val s = core.settings.now
        val tree = s.receiptFolder?.let(Uri::parse) ?: return 0
        val company = s.receiptCompany?.takeIf { core.store.link(it) != null } ?: return 0
        val seen = core.store.meta("scanned").orEmpty().split('\n').toMutableSet()
        var added = 0
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = resolver.query(list, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1).orEmpty(), c.getLong(2))) }
        }.orEmpty()
        found.filter { it.second.startsWith("image/") || it.second == "application/pdf" }.forEach { (id, _, changed) ->
            val key = "$id|$changed"
            if (key in seen) return@forEach
            if (receipt(load(DocumentsContract.buildDocumentUriUsingTree(tree, id)), company, "folder") != null) added++
            seen += key
            core.store.setMeta("scanned", seen.toList().takeLast(5_000).joinToString("\n"))
        }
        return added
    }

    /** A copy other apps may open. */
    fun share(name: String, bytes: ByteArray): Uri {
        val dir = File(core.app.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        val f = File(dir, name.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "file" })
        f.writeBytes(bytes)
        return FileProvider.getUriForFile(core.app, "${core.app.packageName}.fileprovider", f)
    }

    fun openWith(name: String, mime: String, bytes: ByteArray, send: Boolean): Intent {
        val uri = share(name, bytes)
        val i = if (send) Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri) else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        i.clipData = android.content.ClipData.newRawUri(name, uri)
        return Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    companion object {
        const val MAX = 40_000_000
        fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        /** A picture no larger than [side], the right way up. */
        fun decode(bytes: ByteArray, side: Int): Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val turn = when (runCatching { android.media.ExifInterface(bytes.inputStream()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
            val scale = minOf(1f, side.toFloat() / maxOf(b.width, b.height))
            if (turn == 0f && scale == 1f) return b
            return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(scale, scale); postRotate(turn) }, true)
        }
    }
}
