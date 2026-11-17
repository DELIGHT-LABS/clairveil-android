package io.clairveil.core.amount

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

/** A note or single-proof amount. Wallet balances and lifetime totals must use [BaseUnits]. */
public class Amount128 private constructor(public val value: BigInteger) : Comparable<Amount128> {
    public fun toBaseUnits(): BaseUnits = BaseUnits(value)

    /** Unsigned, big-endian plaintext amount, with no sign byte or variable-width encoding. */
    public fun toBytes16(): ByteArray {
        val bytes = value.toByteArray()
        val unsigned = if (bytes.size > BYTE_SIZE) bytes.copyOfRange(1, bytes.size) else bytes
        return ByteArray(BYTE_SIZE).also { unsigned.copyInto(it, BYTE_SIZE - unsigned.size) }
    }

    /** PI23 PublicAmount: the upper 16 bytes must be zero. This does not build the full PI23. */
    public fun toBytes32(): ByteArray = ByteArray(BYTE_SIZE) + toBytes16()

    public fun requirePositive(): Amount128 {
        clairveilRequire(value.signum() > 0, ClairveilErrorCode.INVALID_AMOUNT) { "Withdrawal amount must be positive" }
        return this
    }

    public operator fun plus(other: Amount128): Amount128 = fromBigInteger(value + other.value)

    public operator fun minus(other: Amount128): Amount128 = fromBigInteger(value - other.value)

    override fun compareTo(other: Amount128): Int = value.compareTo(other.value)
    override fun equals(other: Any?): Boolean = other is Amount128 && value == other.value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value.toString()

    public companion object {
        public const val BIT_SIZE: Int = 128
        public const val BYTE_SIZE: Int = 16
        public val MAX_VALUE: BigInteger = BigInteger.ONE.shiftLeft(BIT_SIZE) - BigInteger.ONE
        public val ZERO: Amount128 = Amount128(BigInteger.ZERO)

        public fun fromBigInteger(value: BigInteger): Amount128 {
            clairveilRequire(value.signum() >= 0 && value <= MAX_VALUE, ClairveilErrorCode.INVALID_AMOUNT) {
                "Note or operation amount is outside uint128 range"
            }
            return Amount128(value)
        }

        public fun fromBaseUnits(value: BaseUnits): Amount128 = fromBigInteger(value.value)

        /** Protocol decimal strings are not display input: no signs, whitespace or leading zeros. */
        public fun parse(value: String): Amount128 {
            clairveilRequire(
                value.length in 1..39 && (value == "0" || value.first() in '1'..'9') && value.all { it in '0'..'9' },
                ClairveilErrorCode.INVALID_AMOUNT
            ) { "Amount must be a canonical uint128 decimal string" }
            return fromBigInteger(BigInteger(value))
        }

        public fun fromBytes16(value: ByteArray): Amount128 {
            clairveilRequire(value.size == BYTE_SIZE, ClairveilErrorCode.INVALID_BYTES) { "uint128 amount must be exactly 16 bytes" }
            return fromBigInteger(BigInteger(1, value))
        }

        public fun fromBytes32(value: ByteArray): Amount128 {
            clairveilRequire(value.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_BYTES) { "Amount field must be exactly 32 bytes" }
            clairveilRequire(value.take(BYTE_SIZE).all { it == 0.toByte() }, ClairveilErrorCode.INVALID_AMOUNT) {
                "Amount field exceeds uint128"
            }
            return fromBytes16(value.copyOfRange(BYTE_SIZE, Bytes32.SIZE))
        }

        /** Checked total for one proof only; never use this to total a wallet or multiple operations. */
        public fun sum(amounts: Iterable<BaseUnits>): Amount128 =
            amounts.fold(ZERO) { total, amount -> total + fromBaseUnits(amount) }
    }
}
