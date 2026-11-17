package io.clairveil.core.crypto

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilError
import io.clairveil.core.error.clairveilRequire
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object CryptoPrimitives {
    private const val HMAC_SHA256 = "HmacSHA256"
    private val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            digest.update(part)
        }
        return digest.digest()
    }

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(key, HMAC_SHA256))
        for (part in parts) {
            mac.update(part)
        }
        return mac.doFinal()
    }

    fun hkdfSha256(
        inputKeyMaterial: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int
    ): ByteArray {
        clairveilRequire(length in 1..8160, ClairveilErrorCode.INVALID_BYTES) {
            "HKDF output length must be in 1..8160"
        }
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, inputKeyMaterial)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        try {
            while (offset < length) {
                val block = hmacSha256(prk, previous, info, byteArrayOf(counter.toByte()))
                previous.fill(0)
                previous = block
                val toCopy = minOf(block.size, length - offset)
                block.copyInto(out, offset, 0, toCopy)
                offset += toCopy
                counter += 1
            }
            return out
        } catch (error: Throwable) {
            out.fill(0)
            throw error
        } finally {
            prk.fill(0)
            previous.fill(0)
        }
    }

    fun aesGcmEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(plaintext)
        } catch (e: Exception) {
            clairveilError(ClairveilErrorCode.CRYPTOGRAPHY_FAILED, "AES-GCM encryption failed", e)
        }
    }

    fun aesGcmDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (e: Exception) {
            clairveilError(ClairveilErrorCode.CRYPTOGRAPHY_FAILED, "AES-GCM decryption failed", e)
        }
    }
}
