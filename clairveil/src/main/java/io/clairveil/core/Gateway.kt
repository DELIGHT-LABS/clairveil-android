package io.clairveil.core

public data class ClairveilChainConfig(
    public val chainId: String,
    public val displayName: String? = null,
    public val shieldedAddressPrefix: String = "clairs"
)

public data class ScanPage(
    public val events: List<NormalizedPrivacyEvent>,
    public val nextCursor: ScanCursor?
)

public data class TxResult(
    public val txHash: String,
    public val heightOrBlock: Long? = null,
    public val rawResponse: String? = null
)

public data class DepositSubmitRequest(
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val commitment: Bytes32,
    public val encryptedNote: EncryptedNote
)

public data class TransferSubmitRequest(
    public val payload: TransferPayload,
    public val proofBytes: ByteArray
)

public data class WithdrawSubmitRequest(
    public val payload: WithdrawPayload,
    public val proofBytes: ByteArray
)

public data class PreparedWithdrawSubmitRequest(
    public val payload: PreparedWithdrawPayload
)

public interface ClairveilChainGateway {
    public suspend fun getConfig(): ClairveilChainConfig
    public suspend fun getTreeState(): TreeState
    public suspend fun getMerklePath(commitment: Bytes32): MerklePath
    public suspend fun isNullifierUsed(nullifier: Bytes32): Boolean
    public suspend fun scanEvents(cursor: ScanCursor): ScanPage
    public suspend fun submitDeposit(request: DepositSubmitRequest): TxResult
    public suspend fun submitTransfer(request: TransferSubmitRequest): TxResult
    public suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult
    public suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult =
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "Prepared withdraw relay submit is not implemented for this gateway"
        )
}
