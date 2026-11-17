package io.clairveil.cosmos.config

public data class ClairveilCosmosConfig(
    public val restEndpoint: String,
    public val chainId: String,
    public val accountPrefix: String,
    public val shieldedAddressPrefix: String = "clairs",
    public val denom: String,
    public val displayExponent: Int = 6,
    public val feeAmount: String,
    public val gasLimit: Long
) {
    init {
        require(restEndpoint.isNotBlank()) { "restEndpoint must not be blank" }
        require(chainId.isNotBlank()) { "chainId must not be blank" }
        require(accountPrefix.isNotBlank()) { "accountPrefix must not be blank" }
        require(shieldedAddressPrefix.isNotBlank()) { "shieldedAddressPrefix must not be blank" }
        require(denom.isNotBlank()) { "denom must not be blank" }
        require(displayExponent >= 0) { "displayExponent must be non-negative" }
        require(gasLimit > 0) { "gasLimit must be positive" }
    }
}
