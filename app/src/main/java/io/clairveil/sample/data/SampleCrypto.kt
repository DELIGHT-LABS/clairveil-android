package io.clairveil.sample.data

import java.security.MessageDigest
import java.security.SecureRandom

internal object SampleCrypto {
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    fun keccak256(bytes: ByteArray): ByteArray = org.bouncycastle.jcajce.provider.digest.Keccak.Digest256().digest(bytes)
    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }
}
