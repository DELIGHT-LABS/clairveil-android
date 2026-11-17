package io.clairveil.cosmos.query

import io.clairveil.cosmos.account.CosmosAccountInfo
import io.clairveil.cosmos.transaction.CosmosTxResult
import io.clairveil.query.ClairveilPrivacyReadApi

public interface ClairveilCosmosApi : ClairveilPrivacyReadApi {
    public suspend fun getAccountInfo(address: String): CosmosAccountInfo

    /** Read-only reconciliation; never resubmits. A missing receipt is not proof of failure. */
    public suspend fun getCommittedTx(txHash: String): CosmosTxResult =
        throw io.clairveil.core.error.ClairveilException(io.clairveil.core.error.ClairveilErrorCode.UNSUPPORTED_OPERATION, "Committed Cosmos receipt query is not configured")
    public suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = broadcastTx(txRaw) {}

    /** Invoke onAccepted immediately on acknowledgement, before receipt polling. No compatibility fallback. */
    public suspend fun broadcastTx(txRaw: ByteArray, onAccepted: suspend (String) -> Unit): CosmosTxResult
}
