package io.clairveil.core.crypto

import io.clairveil.core.encoding.Hex

/** Owned secret buffer. Clearing cannot erase exported or runtime/provider copies. */
public class SecretBytes32 private constructor(bytes: ByteArray) : AutoCloseable {
    private val value = bytes.copyOf()
    private var closed = false

    @Synchronized
    internal fun requireOpen() { check(!closed) { "Secret was cleared" } }

    @Synchronized
    public fun exportBytes(): ByteArray {
        check(!closed) { "Secret was cleared" }
        return value.copyOf()
    }

    public fun <T> useBytes(block: (ByteArray) -> T): T {
        val copy = exportBytes()
        return try { block(copy) } finally { copy.fill(0) }
    }

    /** Deliberate backup/prover export. The resulting String cannot be erased. */
    public fun exportHex(): String = useBytes(Hex::encode)

    @Synchronized
    override fun close() {
        value.fill(0)
        closed = true
    }

    internal fun duplicate(): SecretBytes32 = useBytes(::from)
    override fun toString(): String = "SecretBytes32(<redacted>)"

    public companion object {
        public fun from(bytes: ByteArray): SecretBytes32 {
            require(bytes.size == 32) { "Secret must be exactly 32 bytes" }
            return SecretBytes32(bytes)
        }
        public fun fromHex(hex: String): SecretBytes32 {
            val bytes = Hex.decode(hex)
            return try { from(bytes) } finally { bytes.fill(0) }
        }
    }
}
