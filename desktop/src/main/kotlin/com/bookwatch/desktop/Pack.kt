package com.bookwatch.desktop

import me.friwi.jcefmaven.CefAppBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/** Used while building only: unpacks the browser that goes inside the app, and draws its icon file. */
object Pack {
    @JvmStatic fun main(args: Array<String>) {
        CefAppBuilder().apply { setInstallDir(File(args[0])) }.install()
        File(args[1]).writeBytes(ico(listOf(16, 24, 32, 48, 64, 128, 256)))
    }

    /** A Windows icon file: a small table, then one PNG for each size. */
    fun ico(sizes: List<Int>): ByteArray {
        val pictures = sizes.map { s -> ByteArrayOutputStream().also { ImageIO.write(icon(s), "png", it) }.toByteArray() }
        var at = 6 + 16 * sizes.size
        val b = ByteBuffer.allocate(at + pictures.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0).putShort(1).putShort(sizes.size.toShort())
        sizes.forEachIndexed { i, s ->
            val side = if (s == 256) 0.toByte() else s.toByte() // 0 means 256
            b.put(side).put(side).put(0).put(0).putShort(1).putShort(32).putInt(pictures[i].size).putInt(at); at += pictures[i].size
        }
        pictures.forEach(b::put)
        return b.array()
    }
}
