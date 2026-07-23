package io.clairveil.core

public data class ClairveilChainConfig(
    public val chainId: String,
    public val displayName: String? = null,
    public val shieldedAddressPrefix: String = "clairs"
)

public data class ScanPage(
    public val events: List<NormalizedPrivacyEvent>,
    public val nextCursor: ScanCursor?,
    public val hasMore: Boolean = nextCursor != null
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
    public val encryptedNote: EncryptedNote,
    public val proofBytes: ByteArray = ByteArray(0)
) {
    public val hasProof: Boolean
        get() = proofBytes.isNotEmpty()
}

public data class TransferSubmitRequest(
    public val payload: TransferPayload,
    public val proofBytes: ByteArray
)

public data class BatchTransferSubmitRequest(
    public val payload: PreparedBatchTransferPayload,
    public val proof: PreparedBatchTransferProof
)

public data class WithdrawSubmitRequest(
    public val payload: WithdrawPayload,
    public val proofBytes: ByteArray
)

public data class PreparedWithdrawSubmitRequest(
    public val payload: PreparedWithdrawPayload,
    public val chainNowUnix: Long? = null
) {
    init {
        chainNowUnix?.let {
            clairveilRequire(it >= 0L, ClairveilErrorCode.INVALID_PAYLOAD) {
                "chainNowUnix must be non-negative"
            }
        }
    }
}

public data class ChainTime(
    public val unixSeconds: Long
) {
    init {
        clairveilRequire(unixSeconds >= 0L, ClairveilErrorCode.INVALID_PAYLOAD) {
            "chain time must be non-negative"
        }
    }
}

public fun requireRelayChainNowUnix(chainNowUnix: Long?): Long =
    chainNowUnix ?: throw ClairveilException(
        ClairveilErrorCode.INVALID_PAYLOAD,
        "Relayed withdraw submission requires chainNowUnix from the latest chain block time."
    )

public interface ClairveilChainGateway {
    public suspend fun getConfig(): ClairveilChainConfig
    public suspend fun getTreeState(): TreeState
    public suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo =
        unsupportedGatewayQuery("commitment")
    public suspend fun getMerklePath(commitment: Bytes32): MerklePath
    public suspend fun isNullifierUsed(nullifier: Bytes32): Boolean
    public suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> =
        unsupportedGatewayQuery("nullifiers")
    public suspend fun getAuditConfig(): AuditConfig =
        unsupportedGatewayQuery("audit_config")
    public suspend fun getDisclosureConfig(): DisclosureConfig =
        unsupportedGatewayQuery("disclosure_config")
    public suspend fun getCircuitConfig(): CircuitConfig =
        unsupportedGatewayQuery("circuit_config")
    public suspend fun getReserve(denom: String): ReserveState =
        unsupportedGatewayQuery("reserve")
    public suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup =
        unsupportedGatewayQuery("asset_by_denom")
    public suspend fun getAssetById(assetId: Bytes32): AssetRegistryLookup =
        unsupportedGatewayQuery("asset_by_id")
    public suspend fun getCommitmentPathsAtRoot(
        commitments: List<Bytes32>,
        root: Bytes32,
        snapshotHeight: Long
    ): CommitmentPathsAtRoot =
        unsupportedGatewayQuery("commitment_paths_at_root")
    public suspend fun scanPrivacy(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 =
        unsupportedGatewayQuery("privacy_scan")
    public suspend fun scanEvents(cursor: ScanCursor): ScanPage
    public suspend fun scanProjectionEvents(cursor: ScanCursor): ScanEventsPage =
        unsupportedGatewayQuery("scan_events")
    public suspend fun submitDeposit(request: DepositSubmitRequest): TxResult
    public suspend fun submitTransfer(request: TransferSubmitRequest): TxResult
    public suspend fun submitBatchTransfer(request: BatchTransferSubmitRequest): TxResult =
        unsupportedGatewayQuery("batch_transfer")
    public suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult
    public suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult =
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "Prepared withdraw relay submit is not implemented for this gateway"
        )

    private fun unsupportedGatewayQuery(name: String): Nothing =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "Clairveil gateway query is not implemented: $name")
}
