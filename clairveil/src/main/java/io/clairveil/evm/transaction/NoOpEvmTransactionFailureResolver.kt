package io.clairveil.evm.transaction

public object NoOpEvmTransactionFailureResolver : EvmTransactionFailureResolver {
    override fun resolve(txHash: String, receiptJson: String): String? = null
}
