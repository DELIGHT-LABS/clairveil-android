package io.clairveil.sample.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class KeystoreCipher(private val alias: String) {
    private fun key(): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).setKeySize(256).build())
        }.generateKey()
    }
    fun encrypt(namespace: String, plain: ByteArray): ByteArray {
        require(plain.size <= MAX_BLOB_BYTES - 30) { "Encrypted sample partition exceeds its storage limit" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(namespace.encodeToByteArray())
        val encrypted = cipher.doFinal(plain)
        return ByteBuffer.allocate(2 + cipher.iv.size + encrypted.size).put(1.toByte()).put(cipher.iv.size.toByte()).put(cipher.iv).put(encrypted).array()
    }
    fun decrypt(namespace: String, encoded: ByteArray): ByteArray {
        require(encoded.size in 30..MAX_BLOB_BYTES && encoded[0] == 1.toByte()) { "Unsupported encrypted sample record" }
        val length = encoded[1].toInt() and 255
        require(length == 12 && encoded.size >= length + 18)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encoded.copyOfRange(2, 2 + length)))
        cipher.updateAAD(namespace.encodeToByteArray())
        return cipher.doFinal(encoded.copyOfRange(2 + length, encoded.size))
    }
    companion object { private val lock = Any(); const val MAX_BLOB_BYTES = 16 * 1024 * 1024 }
}
