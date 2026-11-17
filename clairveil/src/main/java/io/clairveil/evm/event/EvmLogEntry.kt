package io.clairveil.evm.event

public data class EvmLogEntry(
    public val address: String? = null,
    public val topics: List<ByteArray>,
    public val data: ByteArray,
    public val blockNumber: Long? = null,
    public val transactionHash: String? = null,
    public val logIndex: Long? = null
)
