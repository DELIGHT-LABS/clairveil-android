package io.clairveil.core.types

import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import java.util.Arrays

public class Bytes32 private constructor(bytes: ByteArray) {
    private val value: ByteArray = bytes.copyOf()

    public fun toByteArray(): ByteArray = value.copyOf()

    public fun toHex(prefix: Boolean = false): String {
        val hex = Hex.encode(value)
        return if (prefix) "0x$hex" else hex
    }

    override fun equals(other: Any?): Boolean =
        other is Bytes32 && value.contentEquals(other.value)

    override fun hashCode(): Int = Arrays.hashCode(value)

    override fun toString(): String = toHex(prefix = true)

    public companion object {
        public const val SIZE: Int = 32

        public fun from(bytes: ByteArray): Bytes32 {
            clairveilRequire(bytes.size == SIZE, ClairveilErrorCode.INVALID_BYTES) {
                "Expected 32 bytes, got ${bytes.size}"
            }
            return Bytes32(bytes)
        }

        public fun fromHex(hex: String): Bytes32 = from(Hex.decode(hex))
    }
}
