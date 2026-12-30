package com.bookwatch.desk

import com.bookwatch.shared.domain.ReceiptParser
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.slf4j.LoggerFactory
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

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
        if (!ocrAvailable) return if (WindowsReader.available) WindowsReader.read(file) else ""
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

    companion object {
        const val MAX = 200L * 1024 * 1024
        private val TYPES = mapOf("pdf" to "application/pdf", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "tif" to "image/tiff", "tiff" to "image/tiff")
        fun mime(name: String) = TYPES[name.substringAfterLast('.').lowercase()] ?: "application/octet-stream"
        fun isReceipt(f: File) = !f.name.startsWith(".") && f.extension.lowercase() in TYPES
    }
}
