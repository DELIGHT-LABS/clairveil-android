package io.clairveil.core.amount

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.error.clairveilRequire
import java.math.BigDecimal

/** Parses display amounts without depending on a chain-specific network configuration. */
public object ClairveilAmountParser {
    public fun parseAmount(value: String, denom: String, displayExponent: Int): BaseUnits {
        require(denom.isNotBlank()) { "denom must not be blank" }
        require(displayExponent in 0..255) { "Unsupported display exponent" }
        val trimmed = value.trim()
        val base = trimmed.endsWith(denom)
        val numeric = if (base) trimmed.removeSuffix(denom) else trimmed
        // BigDecimal accepts exponential notation; a short pasted exponent could expand to gigabytes.
        clairveilRequire(numeric.length in 1..2048 && (if (base) INTEGER else DECIMAL).matches(numeric), ClairveilErrorCode.INVALID_AMOUNT) { "Expected a plain non-negative decimal amount" }
        if (base) return BaseUnits.parse(numeric)
        return try {
            BaseUnits(BigDecimal(trimmed).movePointRight(displayExponent).toBigIntegerExact())
        } catch (error: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_AMOUNT,
                "Invalid amount. Use base units like 1000000$denom or a decimal display amount.",
                error
            )
        }
    }
    private val INTEGER = Regex("[0-9]+")
    private val DECIMAL = Regex("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")
}
