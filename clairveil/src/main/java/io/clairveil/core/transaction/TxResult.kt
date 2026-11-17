package io.clairveil.core.transaction

public data class TxResult(
    public val txHash: String,
    public val heightOrBlock: Long? = null,
    public val rawResponse: String? = null
)
