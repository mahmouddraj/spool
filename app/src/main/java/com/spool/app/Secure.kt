package com.spool.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the Yoto login tokens with a key that never leaves the phone's Keystore. */
object Secure {
    private const val ALIAS = "spool_tokens"
    private const val PREFIX = "enc1:"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return gen.generateKey()
    }

    fun isSealed(s: String) = s.startsWith(PREFIX)

    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        val flags = Base64.NO_WRAP or Base64.NO_PADDING
        return PREFIX + Base64.encodeToString(c.iv, flags) + ":" + Base64.encodeToString(ct, flags)
    }

    /** The original text, or null if it can't be read (for example the key was lost). */
    fun open(s: String): String? {
        if (!isSealed(s)) return s
        return try {
            val (iv, ct) = s.removePrefix(PREFIX).split(":")
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP or Base64.NO_PADDING)))
            String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP or Base64.NO_PADDING)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}
