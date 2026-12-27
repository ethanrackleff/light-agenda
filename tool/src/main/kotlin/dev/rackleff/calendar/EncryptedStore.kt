package dev.rackleff.calendar

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json

/** A single atomic, authenticated snapshot keeps calendars and account credentials together. */
internal class EncryptedStore(private val directory: File) : CalendarStore {
    private val file = File(directory, "agenda.v1")
    private val keys get() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun newKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }.generateKey()
    }

    override fun read(): LocalData? {
        if (!file.exists()) return null
        check(file.length() in 29L..MAX_SIZE)
        val key = requireNotNull(keys.getKey(ALIAS, null) as? SecretKey)
        val cipher = Cipher.getInstance(CIPHER)
        val packed = file.readBytes()
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed, 0, IV_SIZE))
        val decrypted = cipher.doFinal(packed, IV_SIZE, packed.size - IV_SIZE)
        return try {
            Json.decodeFromString<LocalData>(decrypted.decodeToString())
        } finally { decrypted.fill(0) }
    }

    override fun write(data: LocalData) {
        val key = keys.getKey(ALIAS, null) as? SecretKey ?: newKey()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_SIZE)
        val bytes = Json.encodeToString(data).encodeToByteArray()
        val encrypted = try { cipher.doFinal(bytes) } finally { bytes.fill(0) }
        check(encrypted.size + IV_SIZE <= MAX_SIZE)
        directory.mkdirs()
        val pending = File.createTempFile("agenda", ".tmp", directory)
        try {
            pending.outputStream().use {
                it.write(cipher.iv)
                it.write(encrypted)
                it.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { pending.delete() }
    }

    override fun clear() {
        Files.deleteIfExists(file.toPath())
        keys.deleteEntry(ALIAS)
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "agenda.v1"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val MAX_SIZE = 20L * 1024 * 1024
    }
}
