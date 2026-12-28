package com.bookwatch.server

import com.bookwatch.shared.domain.ReceiptParser
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.domain.ReceiptLine
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.slf4j.LoggerFactory
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** The files belonging to attachments, one folder per company, named by the attachment's id. */
class Files(private val root: File) {
    init { root.mkdirs() }

    fun file(company: String, id: String) = File(File(root, company), id)

    /** Writes next to the final place and renames, so a file is either whole or not there. */
    fun save(company: String, id: String, write: (File) -> Unit) {
        val target = file(company, id)
        target.parentFile.mkdirs()
        val part = File(target.parentFile, "$id.${newId()}.part")
        try {
            write(part)
            java.nio.file.Files.move(part.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally { part.delete() }
    }
}

/** Gets the text out of a PDF or picture. */
class Reader(private val tesseract: String = System.getenv("TESSERACT") ?: "tesseract", private val language: String = System.getenv("OCR_LANGUAGE") ?: "eng") {
    private val log = LoggerFactory.getLogger("bookwatch.reader")

    val ocrAvailable: Boolean by lazy { runCatching { ProcessBuilder(tesseract, "--version").redirectErrorStream(true).start().let { it.inputStream.readAllBytes(); it.waitFor() == 0 } }.getOrDefault(false) }

    /** Empty when nothing could be read; the receipt then still arrives, just without suggestions. */
    fun text(file: File, name: String): String = try {
        if (name.endsWith(".pdf", true)) pdf(file) else picture(file)
    } catch (e: Exception) {
        log.warn("Couldn't read {}: {}", name, e.toString())
        ""
    }

    private fun pdf(file: File): String = Loader.loadPDF(file).use { doc ->
        val text = PDFTextStripper().apply { sortByPosition = true; endPage = 10 }.getText(doc)
        if (text.count { it.isLetterOrDigit() } >= 20) return text
        // A scan: no text inside, only pictures of pages.
        val renderer = PDFRenderer(doc)
        (0 until minOf(doc.numberOfPages, 5)).joinToString("\n") { i ->
            val page = File.createTempFile("page", ".png")
            try { ImageIO.write(renderer.renderImageWithDPI(i, 300f, ImageType.GRAY), "png", page); picture(page) } finally { page.delete() }
        }
    }

    /**
     * Line by line first: that keeps the prices with their words. Tesseract's column mode reads all names and then all
     * prices, but copes better with some odd layouts, so it is tried when no amount was found.
     */
    private fun picture(file: File): String {
        if (!ocrAvailable) return ""
        val lines = recognize(file, "6")
        if (amounts(lines)) return lines
        return recognize(file, "4").takeIf(::amounts) ?: lines
    }

    private fun amounts(text: String) = ReceiptParser.parse(text, emptyList(), LocalDate.now().toString()).totalCents > 0

    private fun recognize(file: File, mode: String): String {
        val out = File.createTempFile("ocr", ".txt")
        try {
            val p = ProcessBuilder(tesseract, file.absolutePath, "stdout", "-l", language, "--psm", mode)
                .redirectOutput(out).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            if (!p.waitFor(2, TimeUnit.MINUTES)) { p.destroyForcibly(); return "" }
            return out.readText()
        } finally { out.delete() }
    }
}

/**
 * Watches a folder for receipts. Each company has a subfolder named after it; with only one company, files put
 * straight into the inbox count too. Files are only read, never moved or changed: which ones were handled is
 * remembered by their contents, so copying the same receipt in twice adds it once.
 */
class Inbox(private val db: Db, private val files: Files, private val reader: Reader, private val folder: File?) {
    private val log = LoggerFactory.getLogger("bookwatch.inbox")
    private val sizes = HashMap<String, Long>()
    /** Files that were dealt with, as path, size and time, so that they are not read again on every look. */
    private val done = HashSet<String>()

    fun start() {
        folder ?: return
        Thread({
            while (true) {
                runCatching { scan() }.onFailure { log.error("Looking through the inbox failed", it) }
                Thread.sleep(20_000)
            }
        }, "inbox").apply { isDaemon = true }.start()
    }

    fun scan() {
        val root = folder?.takeIf { it.isDirectory } ?: return
        val companies = db.tx { c -> c.query("SELECT company_id, name FROM company WHERE id = company_id AND deleted_at IS NULL ORDER BY created_at") { it.getString(1) to it.getString(2) } }
        val used = HashSet<String>()
        companies.forEach { (id, name) ->
            var slug = name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "company" }
            if (!used.add(slug.lowercase())) slug = "$slug ${id.take(8)}".also { used.add(it.lowercase()) }
            val own = File(root, slug)
            if (!own.isDirectory && !own.mkdir()) log.warn("Can't create {} in the inbox; make it by hand", slug)
            (own.walkTopDown().maxDepth(3).filter { it.isFile } + if (companies.size == 1) root.listFiles().orEmpty().filter { it.isFile }.asSequence() else emptySequence()).filter(::isReceipt).forEach { f ->
                // Still being copied: wait until the size stays the same between two looks.
                val size = f.length(); val mark = "${f.path}|$size|${f.lastModified()}"
                if (mark in done) return@forEach
                if (size == 0L || size > MAX || sizes.put(f.path, size) != size) return@forEach
                runCatching { add(id, f, f.name, null, "inbox"); done += mark; sizes -= f.path }.onFailure { log.error("Couldn't add {}", f.name, it) }
            }
        }
    }

    /** Adds one receipt for approval. False when this very file was added before. */
    fun add(company: String, file: File, name: String, memberId: String?, source: String): Boolean {
        val hash = file.inputStream().use { input ->
            val d = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65_536)
            while (true) { val n = input.read(buffer); if (n < 0) break; d.update(buffer, 0, n) }
            d.digest().joinToString("") { "%02x".format(it) }
        }
        val known = db.tx { c -> c.query("SELECT 1 FROM _inbox WHERE company_id = ? AND hash = ? UNION SELECT 1 FROM receipt WHERE company_id = ? AND file_hash = ?", company, hash, company, hash) { true }.isNotEmpty() }
        if (known) return false
        val text = reader.text(file, name)
        val receipt = newId()
        val attachment = newId()
        files.save(company, attachment) { file.copyTo(it, overwrite = true) }
        return db.tx { c ->
            Books.lock(c, company)
            if (c.run("INSERT INTO _inbox (company_id, hash, name, at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING", company, hash, name, Auth.now()) == 0) return@tx false
            val values = suggest(c, company, text) + mapOf("source" to source, "file_hash" to hash, "raw_text" to text.replace("\u0000", "").take(20_000), "member_id" to memberId, "status" to "review")
            Books.write(c, company, "receipt", receipt, values, memberId, "server")
            Books.write(
                c, company, "attachment", attachment,
                mapOf("owner_table" to "receipt", "owner_id" to receipt, "name" to name, "mime" to mime(name), "size" to file.length(), "sha256" to hash, "date" to LocalDate.now().toString()),
                memberId, "server",
            )
            log.info("Added receipt {}", name)
            true
        }
    }

    /** What the text says, plus what this supplier usually is. */
    private fun suggest(c: java.sql.Connection, company: String, text: String): Row {
        val suppliers = Books.list(c, company, "party", "is_supplier = 1")
        val guess = ReceiptParser.parse(text.replace("\u0000", ""), suppliers.map { it["name"] as String }, LocalDate.now().toString())
        val party = suppliers.firstOrNull { (it["name"] as String).equals(guess.vendor, ignoreCase = true) }
        val last = party?.let { Books.list(c, company, "txn", "party_id = ? AND type = 'expense' ORDER BY date DESC LIMIT 1", it["id"]).firstOrNull() }
        val lines = guess.lines.map { l ->
            val item = party?.takeIf { l.partNumber.isNotEmpty() }?.let { Books.list(c, company, "item_vendor", "party_id = ? AND part_number = ?", it["id"], l.partNumber).firstOrNull()?.get("item_id") }
                ?: Books.list(c, company, "item", "LOWER(name) = LOWER(?)", l.description).firstOrNull()?.get("id")
            ReceiptLine(l.description, l.amountCents, l.qty, l.partNumber, item as String?)
        }
        return mapOf(
            "vendor_name" to guess.vendor, "party_id" to party?.get("id"), "date" to guess.date, "total_cents" to guess.totalCents, "tax_cents" to guess.taxCents,
            "category_id" to (party?.get("category_id") ?: last?.get("category_id")), "lines" to ReceiptParser.encode(lines),
            "account_id" to (last?.get("account_id") ?: Books.read(c, company, "company", listOf(company))[company]?.get("money_account_id")),
        )
    }

    companion object {
        const val MAX = 200L * 1024 * 1024
        private val TYPES = mapOf("pdf" to "application/pdf", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "tif" to "image/tiff", "tiff" to "image/tiff")
        fun mime(name: String) = TYPES[name.substringAfterLast('.').lowercase()] ?: "application/octet-stream"
        fun isReceipt(f: File) = !f.name.startsWith(".") && f.extension.lowercase() in TYPES
    }
}
