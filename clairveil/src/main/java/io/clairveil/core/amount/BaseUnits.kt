package io.clairveil.core.amount

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilError
import io.clairveil.core.error.clairveilRequire
import java.math.BigInteger

/** Unbounded non-negative accounting value. Use [Amount128] at note and single-proof boundaries. */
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
