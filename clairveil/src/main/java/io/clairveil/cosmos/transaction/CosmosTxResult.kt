package io.clairveil.cosmos.transaction

public data class CosmosTxResult(
    public val txHash: String,
    public val height: Long? = null,
    public val code: Int = 0,
    public val rawLog: String? = null
)
