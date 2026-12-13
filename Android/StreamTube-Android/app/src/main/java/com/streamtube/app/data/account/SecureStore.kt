package com.streamtube.app.data.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the sign-in secrets live. */
interface SecureStore {
    fun read(): String?
    fun write(text: String?)
}

/**
 * Keeps the sign-in (OAuth refresh token, youtube.com cookies) encrypted with an AES-256-GCM key
 * that never leaves the Android Keystore. The file sits in [Context.getNoBackupFilesDir], which
 * Android leaves out of cloud backups and device transfers, so the session never leaves the phone.
 */
class KeystoreSecureStore(context: Context) : SecureStore {
    private val file = File(context.noBackupFilesDir, "account.bin")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    @Synchronized
    override fun read(): String? {
        if (!file.exists()) return null
        return runCatching {
            val bytes = file.readBytes()
            val iv = bytes.copyOfRange(0, IV_SIZE)
            val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE), Charsets.UTF_8)
        }.getOrElse {
            // A key lost with a reset lock screen, or a damaged file: the sign-in is gone.
            file.delete()
            null
        }
    }

    @Synchronized
    override fun write(text: String?) {
        if (text == null) { file.delete(); return }
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        val tmp = File(file.parentFile, "account.bin.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private companion object {
        const val ALIAS = "stream_tube_account"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

/** For tests, where the Android Keystore isn't available. */
class MemorySecureStore : SecureStore {
    @Volatile private var text: String? = null
    override fun read() = text
    override fun write(text: String?) { this.text = text }
}
