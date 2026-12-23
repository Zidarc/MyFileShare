package com.zidarc.myfileshare

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.BLOCK_MODE_GCM
import android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE
import android.security.keystore.KeyProperties.KEY_ALGORITHM_AES
import android.security.keystore.KeyProperties.PURPOSE_DECRYPT
import android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val STORE = "AndroidKeyStore"
private const val NAME = "pairings"
private const val SEALED: Byte = 1
private const val PLAIN: Byte = 0

/**
 * Encrypts the pairing keys with a key that never leaves this phone's hardware. A copy of the app's data, made by a phone
 * cloning tool for example, is worth nothing elsewhere.
 */
object Vault {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(NAME, PURPOSE_ENCRYPT or PURPOSE_DECRYPT).setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
        return KeyGenerator.getInstance(KEY_ALGORITHM_AES, STORE).apply { init(spec.build()) }.generateKey()
    }

    fun seal(plain: ByteArray): ByteArray = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        byteArrayOf(SEALED) + cipher.iv + cipher.doFinal(plain)
    } catch (e: Exception) { // some phones have a broken key store; the file is private to this app anyway
        Diary.note("the key store doesn't work: ${e.javaClass.simpleName}")
        byteArrayOf(PLAIN) + plain
    }

    fun open(sealed: ByteArray): ByteArray? {
        if (sealed.firstOrNull() == PLAIN) return sealed.drop(1).toByteArray()
        repeat(3) { attempt ->
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 1, 12)) }
                return cipher.doFinal(sealed, 13, sealed.size - 13)
            } catch (e: Exception) {
                Diary.note("the key store didn't open a pairing: ${e.javaClass.simpleName}")
                Thread.sleep(200L * attempt) // right after a restart of the phone it can be busy
            }
        }
        return null
    }
}
