package com.dealhunter.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Store API keys are written encrypted with a key that never leaves this phone's Android Keystore, so a copy of the settings
 * (a backup restored elsewhere, a pulled file) does not carry usable store keys.
 */
object KeyVault {
    private const val ALIAS = "price_ping_store_keys"
    const val PREFIX = "enc1:"
    private val opened = HashMap<String, String>()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    /** [plain] encrypted for storage. A phone whose Keystore fails keeps the key as before, rather than losing it. */
    @Synchronized
    fun seal(plain: String): String = runCatching {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        (PREFIX + Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)).also { opened[it] = plain }
    }.getOrDefault(plain)

    /** The plain value; a value saved before encryption is returned as it is; null when it cannot be opened on this phone. */
    @Synchronized
    fun open(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return stored
        opened[stored]?.let { return it }
        return runCatching {
            val bytes = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
            String(c.doFinal(bytes, 12, bytes.size - 12)).also { opened[stored] = it }
        }.getOrNull()
    }
}
