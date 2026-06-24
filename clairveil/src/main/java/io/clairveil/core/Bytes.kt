package io.clairveil.core

import java.math.BigInteger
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

public object Hex {
    private val alphabet = "0123456789abcdef".toCharArray()

    public fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        var j = 0
        for (byte in bytes) {
            val v = byte.toInt() and 0xff
            out[j++] = alphabet[v ushr 4]
            out[j++] = alphabet[v and 0x0f]
        }
        return String(out)
    }

    public fun decode(value: String): ByteArray {
        val normalized = value.removePrefix("0x").removePrefix("0X")
        clairveilRequire(normalized.length % 2 == 0, ClairveilErrorCode.INVALID_HEX) {
            "Hex value must have an even number of characters"
        }
        val out = ByteArray(normalized.length / 2)
        var i = 0
        while (i < normalized.length) {
            val hi = normalized[i].digitToIntOrNull(16)
                ?: clairveilError(ClairveilErrorCode.INVALID_HEX, "Invalid hex character at offset $i")
            val lo = normalized[i + 1].digitToIntOrNull(16)
                ?: clairveilError(ClairveilErrorCode.INVALID_HEX, "Invalid hex character at offset ${i + 1}")
            out[i / 2] = ((hi shl 4) or lo).toByte()
            i += 2
        }
        return out
    }
}

public data class AssetId(public val value: String) {
    init {
        clairveilRequire(value.isNotBlank(), ClairveilErrorCode.INVALID_AMOUNT) {
            "Asset id must not be blank"
        }
        clairveilRequire(value.length <= 128, ClairveilErrorCode.INVALID_AMOUNT) {
            "Asset id is too long"
        }
    }
}

public data class BaseUnits(public val value: BigInteger) : Comparable<BaseUnits> {
    init {
        clairveilRequire(value >= BigInteger.ZERO, ClairveilErrorCode.INVALID_AMOUNT) {
            "Amount must be non-negative"
        }
    }

    public operator fun plus(other: BaseUnits): BaseUnits = BaseUnits(value + other.value)

    public operator fun minus(other: BaseUnits): BaseUnits {
        val result = value - other.value
        clairveilRequire(result >= BigInteger.ZERO, ClairveilErrorCode.INVALID_AMOUNT) {
            "Amount subtraction would be negative"
        }
        return BaseUnits(result)
    }

    public fun isZero(): Boolean = value == BigInteger.ZERO

    override fun compareTo(other: BaseUnits): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()

    public companion object {
        public val ZERO: BaseUnits = BaseUnits(BigInteger.ZERO)

        public fun of(value: Long): BaseUnits = BaseUnits(BigInteger.valueOf(value))

        public fun parse(value: String): BaseUnits {
            return try {
                BaseUnits(BigInteger(value))
            } catch (e: NumberFormatException) {
                clairveilError(ClairveilErrorCode.INVALID_AMOUNT, "Invalid base-unit amount", e)
            }
        }
    }
}
