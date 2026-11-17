package io.clairveil.evm.rpc

public data class EvmLogRequest(
    public val fromBlock: Long,
    public val toBlock: Long? = null,
    public val address: String,
    public val topics: List<ByteArray?> = emptyList()
) {
    init {
        require(fromBlock >= 0) { "fromBlock must be non-negative" }
        require(toBlock == null || toBlock >= fromBlock) { "toBlock must be greater than or equal to fromBlock" }
        require(address.isNotBlank()) { "address must not be blank" }
    }
}
