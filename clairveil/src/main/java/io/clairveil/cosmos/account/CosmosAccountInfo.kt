package io.clairveil.cosmos.account

public data class CosmosAccountInfo(
    public val address: String,
    public val accountNumber: Long,
    public val sequence: Long,
    public val publicKeyTypeUrl: String? = null,
    public val publicKeyBytes: ByteArray? = null
)
