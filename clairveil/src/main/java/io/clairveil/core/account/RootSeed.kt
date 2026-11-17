package io.clairveil.core.account

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire

public class RootSeed private constructor(bytes: ByteArray) : AutoCloseable {
    private val value: ByteArray = bytes.copyOf()
    private var closed = false

    @Synchronized
    public fun toByteArray(): ByteArray {
        check(!closed) { "Root seed was cleared" }
        return value.copyOf()
    }

    @Synchronized
    override fun close() { value.fill(0); closed = true }

    override fun toString(): String = "RootSeed(<redacted>)"

    public companion object {
        public fun fromBytes(bytes: ByteArray): RootSeed {
            clairveilRequire(bytes.size == 32, ClairveilErrorCode.INVALID_BYTES) {
                "Root seed must be exactly 32 bytes"
            }
            return RootSeed(bytes)
        }

        public fun random(size: Int = 32): RootSeed {
            clairveilRequire(size == 32, ClairveilErrorCode.INVALID_BYTES) {
                "Root seed must be exactly 32 bytes"
            }
            val bytes = CryptoPrimitives.randomBytes(size)
            return try { RootSeed(bytes) } finally { bytes.fill(0) }
        }
    }
}
