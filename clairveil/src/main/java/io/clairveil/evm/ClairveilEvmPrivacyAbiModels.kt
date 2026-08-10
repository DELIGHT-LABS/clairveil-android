package io.clairveil.evm

import io.clairveil.core.BatchTransferMessageOutput
import io.clairveil.core.Bytes32
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.PreparedDisclosure
import io.clairveil.core.TransferPayload
import java.math.BigInteger

public data class EvmPrivacyActionAuthorization(
    public val effectiveSender: String,
    public val executor: String,
    public val nonce: BigInteger,
    public val deadline: Long,
    public val authorizationKind: Int,
    public val signature: ByteArray
) {
    init {
        ClairveilEvmAddressCodec.evmAddressBytes(effectiveSender)
        ClairveilEvmAddressCodec.evmAddressBytes(executor)
        require(nonce.signum() >= 0) { "authorization nonce must be non-negative" }
        require(deadline > 0) { "authorization deadline must be positive" }
        require(authorizationKind in 0..255) {
            "authorizationKind must fit uint8"
        }
        require(signature.isNotEmpty()) { "authorization signature must not be empty" }
    }
}

public data class EvmBatchTransferRequest(
    public val payload: TransferPayload,
    public val proofBytes: ByteArray
) {
    init {
        require(proofBytes.isNotEmpty()) { "Batch transfer item proof must not be empty" }
    }
}

public data class EvmAuthorizedBatchTransferRequest(
    public val request: EvmBatchTransferRequest,
    public val authorization: EvmPrivacyActionAuthorization
)

public data class EvmLogEntry(
    public val address: String? = null,
    public val topics: List<ByteArray>,
    public val data: ByteArray,
    public val blockNumber: Long? = null,
    public val transactionHash: String? = null,
    public val logIndex: Long? = null
)

public sealed class ClairveilEvmPrivacyEvent {
    public abstract val caller: String
    public abstract val operator: String?

    public data class Deposit(
        override val caller: String,
        override val operator: String? = null,
        public val amount: String,
        public val noteCommitment: ByteArray
    ) : ClairveilEvmPrivacyEvent()

    public data class Transfer(
        override val caller: String,
        override val operator: String? = null,
        public val root: ByteArray
    ) : ClairveilEvmPrivacyEvent()

    public data class Withdraw(
        override val caller: String,
        override val operator: String? = null,
        public val recipient: String,
        public val amount: String
    ) : ClairveilEvmPrivacyEvent()

    public data class SingleProofBatchTransfer(
        override val caller: String,
        override val operator: String? = null,
        public val requestHash: Bytes32,
        public val root: ByteArray,
        public val inputCount: Int,
        public val outputCount: Int
    ) : ClairveilEvmPrivacyEvent()

    public data class BatchTransferItem(
        override val caller: String,
        override val operator: String? = null,
        public val batchId: Bytes32,
        public val itemIndex: Long,
        public val requestHash: Bytes32,
        public val root: ByteArray
    ) : ClairveilEvmPrivacyEvent()
}

public sealed class ClairveilEvmPrivacyCall {
    public data class Deposit(
        public val amount: String,
        public val noteCommitment: Bytes32,
        public val encryptedNote: EncryptedNote,
        public val proofBytes: ByteArray = ByteArray(0)
    ) : ClairveilEvmPrivacyCall()

    public data class Transfer(
        public val root: Bytes32,
        public val nullifiers: List<Bytes32>,
        public val commitments: List<Bytes32>,
        public val encryptedNotes: List<EncryptedNote>,
        public val userPrivacyPolicy: Int = 0,
        public val userDisclosureMode: Int = 0,
        public val preparedUserDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val preparedAuditDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val preparedSelfViewDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val viewTags: List<ByteArray> = emptyList(),
        public val authorization: EvmPrivacyActionAuthorization? = null
    ) : ClairveilEvmPrivacyCall()

    public data class Withdraw(
        public val root: Bytes32,
        public val nullifier: Bytes32,
        public val authorization: EvmPrivacyActionAuthorization? = null
    ) : ClairveilEvmPrivacyCall()

    public data class SingleProofBatchTransfer(
        public val root: Bytes32,
        public val nullifiers: List<Bytes32>,
        public val outputs: List<BatchTransferMessageOutput>,
        public val auditKeyId: String,
        public val auditKeyEpoch: Long,
        public val auditDisclosureTargetPubKey: ByteArray,
        public val expiresAtUnix: Long,
        public val authorization: EvmPrivacyActionAuthorization? = null
    ) : ClairveilEvmPrivacyCall()

    public data class BatchTransfer(
        public val batchId: Bytes32,
        public val transfers: List<Transfer>
    ) : ClairveilEvmPrivacyCall()
}

internal fun EvmPrivacyActionAuthorization.effectiveSenderBytes(): ByteArray =
    ClairveilEvmAddressCodec.evmAddressBytes(effectiveSender)

internal fun EvmPrivacyActionAuthorization.executorBytes(): ByteArray =
    ClairveilEvmAddressCodec.evmAddressBytes(executor)

internal fun evmAddressHex(bytes: ByteArray): String = "0x" + Hex.encode(bytes.asEvmAddressBytes("address"))
