package io.clairveil.evm

public fun interface EvmTransactionFailureResolver {
    public fun resolve(txHash: String, receiptJson: String): String?
}

public object NoOpEvmTransactionFailureResolver : EvmTransactionFailureResolver {
    override fun resolve(txHash: String, receiptJson: String): String? = null
}
