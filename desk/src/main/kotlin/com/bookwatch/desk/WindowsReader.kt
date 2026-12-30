package com.bookwatch.desk

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Windows can read text in pictures by itself. It is reached through PowerShell, which every Windows has. */
internal object WindowsReader {
    val available = System.getProperty("os.name").startsWith("Windows")

    fun read(picture: File): String {
        val script = File.createTempFile("read-picture", ".ps1"); val out = File.createTempFile("ocr", ".txt")
        try {
            script.writeBytes(WindowsReader::class.java.getResourceAsStream("/read-picture.ps1")!!.use { it.readBytes() })
            val p = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath, "-Path", picture.absolutePath)
                .redirectOutput(out).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            if (!p.waitFor(1, TimeUnit.MINUTES)) { p.destroyForcibly(); return "" }
            return rows(out.readText())
        } finally { script.delete(); out.delete() }
    }

    private class Piece(val top: Int, val height: Int, val left: Int, val text: String) { val middle get() = top + height / 2.0 }

    /** Windows reads column by column; on a receipt the price belongs next to its name. */
    fun rows(pieces: String): String {
        val rows = ArrayList<MutableList<Piece>>()
        pieces.lines().mapNotNull { l -> l.trim('\r', '\uFEFF').split('|', limit = 4).takeIf { it.size == 4 }?.let { (t, h, x, s) -> Piece(t.toIntOrNull() ?: return@let null, h.toIntOrNull() ?: return@let null, x.toIntOrNull() ?: return@let null, s) } }
            .sortedBy { it.middle }.forEach { p ->
                val row = rows.lastOrNull()?.takeIf { r -> abs(r.map { it.middle }.average() - p.middle) < p.height * 0.6 }
                if (row != null) row += p else rows += mutableListOf(p)
            }
        return rows.joinToString("\n") { r -> r.sortedBy { it.left }.joinToString(" ") { it.text } }
    }
}
