package io.clairveil.cosmos

import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.EncryptedNote
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.PreparedBatchTransferPayload
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.TransferPayload
import io.clairveil.core.TreeState
import io.clairveil.core.WithdrawPayload

public data class ClairveilCosmosConfig(
    public val restEndpoint: String,
    public val chainId: String = "clairveil-local-1",
    public val accountPrefix: String = "clair",
    public val shieldedAddressPrefix: String = "clairs",
    public val denom: String = "uclair",
    public val displayExponent: Int = 6,
    public val feeAmount: String = "5000uclair",
    public val gasLimit: Long = 300_000,
    public val requireDepositProof: Boolean = true
) {
    init {
        require(restEndpoint.isNotBlank()) { "restEndpoint must not be blank" }
        require(chainId.isNotBlank()) { "chainId must not be blank" }
        require(accountPrefix.isNotBlank()) { "accountPrefix must not be blank" }
        require(shieldedAddressPrefix.isNotBlank()) { "shieldedAddressPrefix must not be blank" }
        require(denom.isNotBlank()) { "denom must not be blank" }
        require(displayExponent >= 0) { "displayExponent must be non-negative" }
        require(gasLimit > 0) { "gasLimit must be positive" }
    }
}

public data class CosmosChainReport(
    public val chainId: String,
    public val treeState: TreeState?,
    public val auditConfigJson: String?,
    public val disclosureConfigJson: String?,
    public val circuitConfigJson: String?,
    public val nodeInfoJson: String?
) {
    public val hasPrivacyRestQueries: Boolean
        get() = treeState != null ||
            auditConfigJson != null ||
            disclosureConfigJson != null ||
            circuitConfigJson != null

    public val hasClairveilPrivacyModule: Boolean
        get() = nodeInfoJson?.contains("github.com/DELIGHT-LABS/clairveil") == true

    public val hasPrivacyDeploymentSignal: Boolean
        get() = hasClairveilPrivacyModule || hasPrivacyRestQueries
}

public data class CosmosScanCursor(
    public val height: Long = 0,
    public val pageKey: String? = null,
    public val limit: Int? = null,
    public val sequence: Long = 0,
    public val eventTypes: List<String> = emptyList()
) {
    init {
        require(height >= 0) { "height must be non-negative" }
        require(sequence >= 0) { "sequence must be non-negative" }
        require(limit == null || limit > 0) { "limit must be positive" }
        require(eventTypes.none { it.isBlank() }) { "eventTypes must not contain blank values" }
    }
}

public data class CosmosEventPage(
    public val events: List<NormalizedPrivacyEvent>,
    public val nextCursor: CosmosScanCursor?
)

public data class CosmosAccountInfo(
    public val address: String,
    public val accountNumber: Long,
    public val sequence: Long,
    public val publicKeyTypeUrl: String? = null,
    public val publicKeyBytes: ByteArray? = null
)

public data class CosmosTxResult(
    public val txHash: String,
    public val height: Long? = null,
    public val code: Int = 0,
    public val rawLog: String? = null
)

public sealed class CosmosClairveilMsg {
    public abstract val typeUrl: String

    public data class Deposit(
        public val creator: String,
        public val amount: String,
        public val noteCommitment: Bytes32,
        public val encryptedNote: EncryptedNote,
        public val proofBytes: ByteArray = ByteArray(0)
    ) : CosmosClairveilMsg() {
        override val typeUrl: String = ClairveilProtocol.MSG_DEPOSIT_TYPE_URL
    }

    public data class Transfer(
        public val creator: String,
        public val payload: TransferPayload,
        public val payloadHash: Bytes32,
        public val proofBytes: ByteArray,
        public val payloadJsonHint: String? = null
    ) : CosmosClairveilMsg() {
        override val typeUrl: String = ClairveilProtocol.MSG_TRANSFER_TYPE_URL
    }

    public data class BatchTransfer(
        public val creator: String,
        public val payload: PreparedBatchTransferPayload,
        public val proof: PreparedBatchTransferProof
    ) : CosmosClairveilMsg() {
        override val typeUrl: String = ClairveilProtocol.MSG_BATCH_TRANSFER_TYPE_URL
    }

    public data class Withdraw(
        public val creator: String,
        public val payload: WithdrawPayload,
        public val amount: String,
        public val recipient: String,
        public val chainId: String,
        public val expiresAtUnix: Long,
        public val payloadHash: Bytes32,
        public val nullifier: Bytes32,
        public val proofBytes: ByteArray
    ) : CosmosClairveilMsg() {
        override val typeUrl: String = ClairveilProtocol.MSG_WITHDRAW_TYPE_URL
    }

    public data class PreparedWithdraw(
        public val creator: String,
        public val payload: PreparedWithdrawPayload
    ) : CosmosClairveilMsg() {
        override val typeUrl: String = ClairveilProtocol.MSG_WITHDRAW_TYPE_URL
    }
}

public data class CosmosUnsignedTx(
    public val signerAddress: String,
    public val accountInfo: CosmosAccountInfo,
    public val messages: List<CosmosClairveilMsg>,
    public val feeAmount: String,
    public val gasLimit: Long,
    public val memo: String = ""
)

public data class CosmosSignRequest(
    public val signDocBytes: ByteArray,
    public val unsignedTx: CosmosUnsignedTx,
    public val bodyBytes: ByteArray = ByteArray(0),
    public val authInfoBytes: ByteArray = ByteArray(0)
)

public data class CosmosSignedTx(
    public val txRawBytes: ByteArray
)

public interface CosmosTxEncoder {
    public fun buildSignRequest(unsignedTx: CosmosUnsignedTx, publicKey: ByteArray, chainId: String): CosmosSignRequest
    public fun buildSignedTx(signRequest: CosmosSignRequest, signature: ByteArray): CosmosSignedTx
}

public class UnsupportedCosmosTxEncoder : CosmosTxEncoder {
    override fun buildSignRequest(unsignedTx: CosmosUnsignedTx, publicKey: ByteArray, chainId: String): CosmosSignRequest {
        throw UnsupportedOperationException(
            "Cosmos TxRaw protobuf encoder is not configured. Generate clairveil.privacy.v1 bindings and provide a CosmosTxEncoder."
        )
    }

    override fun buildSignedTx(signRequest: CosmosSignRequest, signature: ByteArray): CosmosSignedTx {
        throw UnsupportedOperationException(
            "Cosmos TxRaw protobuf encoder is not configured. Generate clairveil.privacy.v1 bindings and provide a CosmosTxEncoder."
        )
    }
}

internal fun BaseUnits.toCosmosCoin(denom: String): String = "${value}$denom"
