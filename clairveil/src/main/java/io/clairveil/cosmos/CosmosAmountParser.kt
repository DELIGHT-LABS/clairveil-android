package io.clairveil.cosmos

import io.clairveil.core.BaseUnits
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import java.math.BigDecimal
import java.math.BigInteger

public object CosmosAmountParser {
    public fun parseAmount(value: String, config: ClairveilCosmosConfig): BaseUnits {
        val trimmed = value.trim()
        if (trimmed.endsWith(config.denom)) {
            val base = trimmed.removeSuffix(config.denom)
            return BaseUnits.parse(base)
        }
        return try {
            val scale = BigDecimal.TEN.pow(config.displayExponent)
            val decimal = BigDecimal(trimmed)
            val units = decimal.multiply(scale).toBigIntegerExact()
            BaseUnits(units)
        } catch (e: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_AMOUNT,
                "Invalid Cosmos amount. Use base units like 1000000${config.denom} or a decimal display amount.",
                e
            )
        }
    }

    public fun formatCoin(amount: BaseUnits, denom: String): String = "${amount.value}$denom"

    public fun parseCoinAmount(coin: String, denom: String): BigInteger {
        val trimmed = coin.trim()
        require(trimmed.endsWith(denom)) { "Coin must end with denom $denom" }
        return BigInteger(trimmed.removeSuffix(denom))
    }
}
