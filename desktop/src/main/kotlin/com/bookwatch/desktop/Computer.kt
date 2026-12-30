package com.bookwatch.desktop

import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.store.Turns
import com.bookwatch.shared.sync.DeviceKeys
import com.bookwatch.shared.sync.FileVault
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Where BookWatch keeps things on this computer. BOOKWATCH_HOME puts them somewhere else. */
fun homeFolder(): File {
    System.getenv("BOOKWATCH_HOME")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    val user = File(System.getProperty("user.home")); val os = System.getProperty("os.name")
    return when {
        os.startsWith("Windows") -> File(System.getenv("LOCALAPPDATA")?.let(::File) ?: File(user, "AppData/Local"), "BookWatch")
        os.startsWith("Mac") -> File(user, "Library/Application Support/BookWatch")
        else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let(::File) ?: File(user, ".local/share"), "bookwatch")
    }
}

/** Writes beside the file and renames, so that a computer that stops halfway never leaves half a file. */
fun File.replaceWith(bytes: ByteArray) {
    parentFile.mkdirs()
    val part = File(parentFile, "$name.${newId()}.part")
    try {
        part.outputStream().use { it.write(bytes); it.fd.sync() }
        Files.move(part.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally { part.delete() }
}

/** Keeps text so that only this person on this computer can read it. */
interface Secrets {
    fun read(name: String): String?
    fun write(name: String, text: String)
    fun remove(name: String)
}

/** Encrypted by Windows with the person's own Windows login. */
class WindowsSecrets(private val folder: File) : Secrets {
    private fun file(name: String) = File(folder, name.filter { it.isLetterOrDigit() || it == '-' } + ".login")
    // A changed Windows account means signing in again, nothing worse.
    override fun read(name: String) = file(name).takeIf { it.isFile }?.let { f -> runCatching { Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(f.readText())).decodeToString() }.getOrNull() }
    override fun write(name: String, text: String) = file(name).replaceWith(Base64.getEncoder().encode(Crypt32Util.cryptProtectData(text.encodeToByteArray())))
    override fun remove(name: String) { file(name).delete() }
}

/** Until the keychains of the other systems are built in, a login there lasts until BookWatch is closed. */
class ForgetfulSecrets : Secrets {
    private val kept = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun read(name: String) = kept[name]
    override fun write(name: String, text: String) { kept[name] = text }
    override fun remove(name: String) { kept.remove(name) }
}

class ThisComputer(override val id: String, private val secrets: Secrets) : DeviceKeys {
    override val name: String = (System.getenv("COMPUTERNAME") ?: runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull() ?: "Computer").take(60)
    override fun token(connection: String) = secrets.read(connection)
    override fun saveToken(connection: String, token: String) = secrets.write(connection, token)
    override fun forget(connection: String) = secrets.remove(connection)
}

/** Pictures and other files, one per attachment. */
class FolderVault(private val folder: File) : FileVault {
    private fun file(id: String) = File(folder, id.also { require(com.bookwatch.shared.schema.isUuid(it)) { "not an id" } })
    override suspend fun read(id: String): ByteArray? = file(id).takeIf { it.isFile }?.readBytes()
    override suspend fun write(id: String, bytes: ByteArray) = file(id).replaceWith(bytes)
    override suspend fun remove(id: String) { file(id).delete() }
}

/** Saving a page and a sync in the background take turns with the database. */
class OneAtATime : Turns {
    private val lock = ReentrantLock()
    override fun <R> take(block: () -> R): R = lock.withLock(block)
}
