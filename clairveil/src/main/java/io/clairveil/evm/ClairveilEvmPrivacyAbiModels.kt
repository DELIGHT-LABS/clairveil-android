package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.EncryptedNote
import io.clairveil.core.PreparedDisclosure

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

    public data class Deposit(
        override val caller: String,
        public val amount: String,
        public val noteCommitment: ByteArray
    ) : ClairveilEvmPrivacyEvent()

    public data class Transfer(
        override val caller: String,
        public val root: ByteArray
    ) : ClairveilEvmPrivacyEvent()

    public data class Withdraw(
        override val caller: String,
        public val recipient: String,
        public val amount: String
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
        public val viewTags: List<ByteArray> = emptyList()
    ) : ClairveilEvmPrivacyCall()

    public data class Withdraw(
        public val root: Bytes32,
        public val nullifier: Bytes32
    ) : ClairveilEvmPrivacyCall()
}
