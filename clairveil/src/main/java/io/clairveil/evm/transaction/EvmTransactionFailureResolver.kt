package io.clairveil.evm.transaction

public fun interface EvmTransactionFailureResolver {
    public fun resolve(txHash: String, receiptJson: String): String?
}
