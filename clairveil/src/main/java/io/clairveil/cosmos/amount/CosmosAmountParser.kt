package io.clairveil.cosmos.amount

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.amount.ClairveilAmountParser
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import java.math.BigInteger

public object CosmosAmountParser {
    public fun parseAmount(value: String, config: ClairveilCosmosConfig): BaseUnits =
        ClairveilAmountParser.parseAmount(value, config.denom, config.displayExponent)

    public fun formatCoin(amount: BaseUnits, denom: String): String = "${amount.value}$denom"

    public fun parseCoinAmount(coin: String, denom: String): BigInteger {
        val trimmed = coin.trim()
        require(trimmed.endsWith(denom)) { "Coin must end with denom $denom" }
        return BigInteger(trimmed.removeSuffix(denom))
    }
}
