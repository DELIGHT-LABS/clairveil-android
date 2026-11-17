package io.clairveil.evm.rpc

public data class EvmCall(
    public val to: String,
    public val valueWei: String = "0",
    public val data: ByteArray,
    public val gasLimit: Long? = null
)
