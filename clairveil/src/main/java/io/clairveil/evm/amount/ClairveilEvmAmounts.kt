package io.clairveil.evm.amount

import io.clairveil.core.amount.BaseUnits
import java.math.BigDecimal
import java.math.BigInteger

public object ClairveilEvmAmounts {
    public fun parse(
        value: String,
        denom: String,
        decimals: Int = 18,
        symbol: String? = null
    ): BaseUnits {
        require(denom.isNotBlank()) { "denom must not be blank" }
        require(decimals >= 0) { "decimals must be non-negative" }
        val trimmed = value.trim()
        if (trimmed.endsWith(denom, ignoreCase = true)) {
            val raw = trimmed.dropLast(denom.length).trim().ifBlank { "0" }
            return BaseUnits(BigInteger(raw))
        }
        val display = if (!symbol.isNullOrBlank() && trimmed.endsWith(symbol, ignoreCase = true)) {
            trimmed.dropLast(symbol.length).trim()
        } else {
            trimmed
        }.ifBlank { "0" }
        val units = BigDecimal(display)
            .multiply(BigDecimal.TEN.pow(decimals))
            .toBigIntegerExact()
        return BaseUnits(units)
    }

    public fun format(
        value: BigInteger,
        decimals: Int = 18
    ): String {
        require(decimals >= 0) { "decimals must be non-negative" }
        if (decimals == 0) return value.toString()
        val divisor = BigInteger.TEN.pow(decimals)
        val whole = value.divide(divisor)
        val fraction = value.mod(divisor)
        if (fraction == BigInteger.ZERO) return whole.toString()
        return whole.toString() + "." + fraction.toString().padStart(decimals, '0').trimEnd('0')
    }
}
