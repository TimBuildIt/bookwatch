package com.bookwatch.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bookwatch.shared.schema.newId
import com.bookwatch.shared.sync.FileVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** This phone's id and its logins. They are encrypted with a key that can't leave the phone, and never backed up. */
class Device(context: Context) : com.bookwatch.shared.sync.DeviceKeys {
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    override val name get() = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".take(60)
    override val id: String = prefs.getString("id", null) ?: newId().also { prefs.edit().putString("id", it).commit() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    override fun token(connection: String): String? = prefs.getString("t:$connection", null)?.let { saved ->
        // A key lost with a system reset means signing in again, nothing worse.
        runCatching {
            val b = Base64.decode(saved, Base64.NO_WRAP)
            Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }.doFinal(b, 12, b.size - 12).decodeToString()
        }.getOrNull()
    }

    override fun saveToken(connection: String, token: String) {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key()) }
        prefs.edit().putString("t:$connection", Base64.encodeToString(c.iv + c.doFinal(token.encodeToByteArray()), Base64.NO_WRAP)).commit()
    }

    override fun forget(connection: String) { prefs.edit().remove("t:$connection").commit() }

    private companion object { const val KEY = "bookwatch-logins"; const val AES = "AES/GCM/NoPadding" }
}

/** Pictures, videos and PDFs on this phone, one file per attachment. */
class Vault(context: Context) : FileVault {
    private val folder = File(context.filesDir, "files").apply { mkdirs() }
    fun file(id: String) = File(folder, id)
    override suspend fun read(id: String): ByteArray? = withContext(Dispatchers.IO) { file(id).takeIf { it.isFile }?.readBytes() }
    override suspend fun write(id: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        // Written beside it first, so a phone that dies halfway never leaves half a picture.
        val part = File(folder, "$id.part")
        part.outputStream().use { it.write(bytes); it.fd.sync() }
        if (!part.renameTo(file(id))) throw java.io.IOException("The file can't be saved.")
    }
    override suspend fun remove(id: String) { withContext(Dispatchers.IO) { file(id).delete() } }
}
