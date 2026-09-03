package io.clairveil.evm

import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilNote
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.EncryptedNote
import io.clairveil.core.NullifierUsage
import io.clairveil.core.PreparedBatchTransferPayload
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.TransferPayload
import io.clairveil.core.TxResult
import io.clairveil.core.WithdrawPayload
import io.clairveil.cosmos.CosmosChainReport
import java.math.BigInteger

public data class ClairveilEvmWalletConfig(
    public val evm: ClairveilEvmConfig,
    public val nativeSymbol: String? = null,
    public val nativeDecimals: Int = evm.displayExponent,
    public val maxScanPages: Int = 2_000
) {
    init {
        require(nativeSymbol == null || nativeSymbol.isNotBlank()) { "nativeSymbol must not be blank" }
        require(nativeDecimals >= 0) { "nativeDecimals must be non-negative" }
        require(maxScanPages > 0) { "maxScanPages must be positive" }
    }
}

public data class ClairveilEvmAccount(
    public val transparentAddress: String,
    public val transparentPublicKey: ByteArray,
    public val accountAddress: String,
    public val rootSigningMessage: ByteArray,
    public val rootSignature: ByteArray,
    public val material: PrivacyMaterial
)

public data class ClairveilEvmRecoveredNote(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val nullifier: Bytes32,
    public val txHash: String?,
    public val heightOrBlock: Long?,
    public val isSpent: Boolean,
    public val nullifierStatus: NullifierUsage = if (isSpent) {
        NullifierUsage.SPENT
    } else {
        NullifierUsage.VERIFIED_UNSPENT
    }
) {
    public fun spendable(): Boolean = !isSpent && nullifierStatus == NullifierUsage.VERIFIED_UNSPENT
}

public data class ClairveilEvmBalance(
    public val transparentWei: BigInteger?,
    public val transparentError: String?,
    public val shieldedBaseUnits: BaseUnits,
    public val shieldedSpendableNotes: List<ClairveilEvmRecoveredNote>,
    public val transparentSource: String = ClairveilEvmTransparentBalanceSource.UNAVAILABLE
) {
    public val hasTransparentBalance: Boolean get() = transparentWei != null
}

public data class ClairveilEvmScanRequest(
    public val fromBlock: Long = 0,
    public val blockLimit: Int = 9_999,
    public val maxPages: Int = 2_000
) {
    init {
        require(fromBlock >= 0) { "fromBlock must be non-negative" }
        require(blockLimit > 0) { "blockLimit must be positive" }
        require(maxPages > 0) { "maxPages must be positive" }
    }
}

public data class ClairveilEvmAutoPlanOptions(
    public val enabled: Boolean = false,
    public val autoDummy: Boolean = false,
    public val autoSign: Boolean = false,
    public val maxSteps: Int = 6,
    public val scanRequest: ClairveilEvmScanRequest = ClairveilEvmScanRequest(),
    public val rescanAfterStep: Boolean = true,
    public val allowFinalAction: Boolean = true
) {
    init {
        require(maxSteps > 0) { "maxSteps must be positive" }
    }
}

public data class ClairveilEvmScanResult(
    public val eventCount: Int,
    public val notes: List<ClairveilEvmRecoveredNote>,
    public val spentNullifiers: Set<Bytes32>,
    public val pagesScanned: Int,
    public val nextBlock: Long?,
    public val hasMore: Boolean
)

public data class ClairveilEvmDepositResult(
    public val tx: TxResult,
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val encryptedNote: EncryptedNote,
    public val amount: BaseUnits
)

public data class ClairveilEvmPreparedDeposit(
    public val request: DepositSubmitRequest,
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val encryptedNote: EncryptedNote,
    public val amount: BaseUnits
)

public enum class ClairveilEvmAutoPlanAction {
    PREPARE_DUMMY,
    SELF_MERGE,
    FINAL_TRANSFER,
    WITHDRAW
}

public data class ClairveilEvmAutoPlanStep(
    public val action: ClairveilEvmAutoPlanAction,
    public val tx: TxResult,
    public val selectedInputCount: Int = 0,
    public val outputCount: Int = 0,
    public val selectedInputTotal: BaseUnits = BaseUnits.ZERO,
    public val changeAmount: BaseUnits? = null
)

public data class ClairveilEvmAutoPlanProgress(
    public val action: ClairveilEvmAutoPlanAction,
    public val step: ClairveilEvmAutoPlanStep? = null,
    public val transfer: ClairveilEvmTransferResult? = null,
    public val withdraw: ClairveilEvmWithdrawResult? = null,
    public val preparedWithdraw: ClairveilEvmPreparedWithdrawResult? = null,
    public val recoveredNotes: List<ClairveilEvmRecoveredNote> = emptyList(),
    public val requiresRescan: Boolean = false
) {
    public val isFinal: Boolean
        get() = transfer != null || withdraw != null || preparedWithdraw != null
}

public data class ClairveilEvmTransferResult(
    public val tx: TxResult,
    public val payload: TransferPayload,
    public val selectedInputCount: Int,
    public val outputCount: Int,
    public val changeAmount: BaseUnits?,
    public val autoPlanSteps: List<ClairveilEvmAutoPlanStep> = emptyList(),
    public val recoveredNotes: List<ClairveilEvmRecoveredNote> = emptyList()
)

public data class ClairveilEvmPreparedTransfer(
    public val payload: TransferPayload,
    public val proofBytes: ByteArray,
    public val selectedInputCount: Int,
    public val outputCount: Int,
    public val changeAmount: BaseUnits?
)

public data class ClairveilEvmBatchTransferResult(
    public val tx: TxResult,
    public val payload: PreparedBatchTransferPayload,
    public val selectedInputCount: Int,
    public val outputCount: Int,
    public val recoveredNotes: List<ClairveilEvmRecoveredNote> = emptyList()
)

public data class ClairveilEvmWithdrawResult(
    public val tx: TxResult,
    public val payload: WithdrawPayload,
    public val commitment: Bytes32,
    public val autoPlanSteps: List<ClairveilEvmAutoPlanStep> = emptyList(),
    public val recoveredNotes: List<ClairveilEvmRecoveredNote> = emptyList()
)

public data class ClairveilEvmPreparedDirectWithdraw(
    public val payload: WithdrawPayload,
    public val proofBytes: ByteArray,
    public val commitment: Bytes32
)

public data class ClairveilEvmPreparedWithdrawResult(
    public val preparedPayload: PreparedWithdrawPayload,
    public val payload: WithdrawPayload,
    public val commitment: Bytes32,
    public val autoPlanSteps: List<ClairveilEvmAutoPlanStep> = emptyList(),
    public val recoveredNotes: List<ClairveilEvmRecoveredNote> = emptyList()
)

public data class ClairveilEvmCapabilities(
    public val evmBlockNumber: Long?,
    public val evmError: String?,
    public val privacyPrecompileDeployed: Boolean,
    public val privacyModuleDetected: Boolean,
    public val privacyRestAvailable: Boolean,
    public val treeStateAvailable: Boolean,
    public val auditConfigAvailable: Boolean,
    public val chainReport: CosmosChainReport?,
    public val privacyQueryError: String?
)
