package io.clairveil.evm

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.TransferPayload
import io.clairveil.core.TxResult
import io.clairveil.core.WithdrawPayload
import java.math.BigInteger

public interface EvmRpcClient {
    public suspend fun call(to: String, data: ByteArray, blockTag: String = "latest"): ByteArray
    public suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult
    public suspend fun getBlockNumber(): Long =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC block-number query is not implemented")

    public suspend fun getBalanceWei(address: String, blockTag: String = "latest"): BigInteger =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC balance query is not implemented")

    public suspend fun getLogs(request: EvmLogRequest): List<EvmLogEntry> =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC log scanning is not implemented")

    public suspend fun getTransactionInput(txHash: String): ByteArray? =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "EVM RPC transaction lookup is not implemented")
}

public interface EvmSigner {
    public suspend fun address(): String
    public suspend fun signTransaction(call: EvmCall): ByteArray
    public suspend fun signRootMessage(message: ByteArray): ByteArray
}

public interface ClairveilPrivacyAbiAdapter {
    public fun encodeDeposit(request: DepositSubmitRequest): EvmCall
    public fun encodeTransfer(payload: TransferPayload, proofBytes: ByteArray): EvmCall
    public fun encodeWithdraw(payload: WithdrawPayload, proofBytes: ByteArray): EvmCall
    public fun encodePreparedWithdraw(payload: PreparedWithdrawPayload): EvmCall =
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "Prepared withdraw ABI encoding is not implemented"
        )
}
