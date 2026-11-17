package io.clairveil.evm.rpc

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.transaction.TxResult
import io.clairveil.evm.event.EvmLogEntry
import java.math.BigInteger

public interface EvmRpcClient {
    public suspend fun call(to: String, data: ByteArray, blockTag: String = "latest"): ByteArray

    /** Simulate the exact sender, destination, calldata and value without signing or broadcasting. */
    public suspend fun simulate(from: String, call: EvmCall): ByteArray =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "A sender-aware eth_call is required for privacy writes")

    public suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult = sendRawTransaction(rawTransaction) {}

    /** Acceptance must be persisted before receipt polling; old single-method adapters are not supported. */
    public suspend fun sendRawTransaction(rawTransaction: ByteArray, onAccepted: suspend (String) -> Unit): TxResult

    public suspend fun getChainId(): Long =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "eth_chainId is required for privacy writes")

    public suspend fun getBlockNumber(): Long =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC block-number query is not implemented")

    public suspend fun getBalanceWei(address: String, blockTag: String = "latest"): BigInteger =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC balance query is not implemented")

    public suspend fun getLogs(request: EvmLogRequest): List<EvmLogEntry> =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC log scanning is not implemented")

    public suspend fun getTransactionInput(txHash: String): ByteArray? =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC transaction lookup is not implemented")
}
