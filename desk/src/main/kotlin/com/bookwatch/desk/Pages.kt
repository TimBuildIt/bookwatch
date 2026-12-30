package com.bookwatch.desk

/** Something that can't be done, with the HTTP status that says why. */
class Refused(val status: Int, message: String) : Exception(message)

/** The files of the web page. */
object Pages {
    private val types = mapOf(
        "app.js" to "application/javascript", "pages.js" to "application/javascript", "computer.js" to "application/javascript", "app.css" to "text/css", "icon.svg" to "image/svg+xml",
    )

    /** Null for anything that isn't part of the page. */
    fun type(name: String): String? = types[name]

    fun read(name: String): ByteArray = Pages::class.java.getResourceAsStream("/web/$name")!!.use { it.readBytes() }
}
