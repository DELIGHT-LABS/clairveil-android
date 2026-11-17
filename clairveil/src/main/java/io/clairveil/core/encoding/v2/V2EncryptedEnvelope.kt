package io.clairveil.core.encoding.v2

import java.nio.ByteBuffer

/** Detached recovery/disclosure frame, not the mandatory Suite 2 audit envelope. */
public class V2EncryptedEnvelope private constructor(public val kind: V2EnvelopeKind, rawCiphertext: ByteArray) {
    private val raw = rawCiphertext.copyOf()
    public fun ciphertext(): ByteArray = raw.copyOf()
    public fun toByteArray(): ByteArray = ByteBuffer.allocate(20 + raw.size).apply {
        put(V2Encoding.tag("clairveil.encrypted-envelope.v2"))
        putShort(2)
        put(kind.wireValue.toByte())
        put(0)
        put(raw)
    }.array()
    public companion object {
        public fun wrap(kind: V2EnvelopeKind, ciphertext: ByteArray): V2EncryptedEnvelope {
            require(ciphertext.size == kind.ciphertextSize) { "V2 envelope ciphertext length mismatch" }
            return V2EncryptedEnvelope(kind, ciphertext)
        }
        public fun decode(bytes: ByteArray, expectedKind: V2EnvelopeKind): V2EncryptedEnvelope {
            require(bytes.size == 20 + expectedKind.ciphertextSize) { "V2 envelope length mismatch" }
            val buffer = ByteBuffer.wrap(bytes)
            val domain = ByteArray(16).also { buffer.get(it) }
            require(domain.contentEquals(V2Encoding.tag("clairveil.encrypted-envelope.v2"))) { "Invalid V2 envelope domain" }
            require(buffer.short.toInt() == 2 && buffer.get().toInt() == expectedKind.wireValue && buffer.get().toInt() == 0) { "Invalid V2 envelope version, kind or flags" }
            return wrap(expectedKind, bytes.copyOfRange(20, bytes.size))
        }
    }
}
