package io.clairveil.cosmos.transaction

import io.clairveil.cosmos.account.CosmosAccountInfo

public data class CosmosUnsignedTx(
    public val signerAddress: String,
    public val accountInfo: CosmosAccountInfo,
    public val messages: List<CosmosClairveilMsg>,
    public val feeAmount: String,
    public val gasLimit: Long,
    public val memo: String = ""
)
