package io.clairveil.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

public data class TreeState(
    public val root: Bytes32,
    public val height: Long,
    public val size: Long,
    public val depth: Int = 0,
    public val initialized: Boolean = size > 0,
    public val maxLeaves: Long = 0,
    public val remainingLeaves: Long = 0
) {
    public val leafCount: Long
        get() = size
}

public data class MerklePath(
    public val root: Bytes32,
    public val siblings: List<Bytes32>,
    public val leafIndex: Long,
    public val pathHelper: List<Int> = emptyList()
) {
    init {
        clairveilRequire(leafIndex >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Merkle leaf index must be non-negative"
        }
    }
}

public data class TransferInput(
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val commitment: Bytes32,
    public val nullifier: Bytes32,
    public val merklePath: MerklePath,
    public val note: ClairveilNote? = null,
    public val noteHashSignature: ByteArray = ByteArray(0)
)

public data class TransferOutput(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val encryptedNote: EncryptedNote,
    public val viewTag: ByteArray = ByteArray(0)
) {
    init {
        clairveilRequire(
            viewTag.isEmpty() || viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH,
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Transfer output view tag must be ${ClairveilProtocol.VIEW_TAG_LENGTH} bytes"
        }
    }
}

/**
 * Legacy summary disclosure model kept for backward compatibility.
 * Prefer DisclosureV4Payload + PreparedDisclosure for decode/verify flows.
 */
public data class DisclosurePayload(
    public val version: String,
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val recipient: String,
    public val memo: String? = null,
    public val digest: Bytes32
)

public data class PreparedDisclosure(
    public val digest: Bytes32?,
    public val targetPubKey: ByteArray = ByteArray(0),
    public val payload: ByteArray = ByteArray(0)
)

public enum class TransferDisclosurePolicy(public val wireValue: Int) {
    ALL_PRIVATE(0),
    AMOUNT(1),
    TO(2),
    AMOUNT_TO(3),
    FROM(4),
    AMOUNT_FROM(5),
    FROM_TO(6),
    AMOUNT_FROM_TO(7);

    public val disclosesAmount: Boolean
        get() = (wireValue and AMOUNT.wireValue) != 0

    public val disclosesTo: Boolean
        get() = (wireValue and TO.wireValue) != 0

    public val disclosesFrom: Boolean
        get() = (wireValue and FROM.wireValue) != 0

    public companion object {
        public fun fromWireValue(value: Int): TransferDisclosurePolicy =
            values().firstOrNull { it.wireValue == value }
                ?: throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Unsupported transfer disclosure policy wire value: $value"
                )
    }
}

public enum class UserDisclosureMode(public val wireValue: Int) {
    NONE(0),
    PUBLIC(1),
    RECIPIENT_ENCRYPTED(2);

    public companion object {
        public fun fromWireValue(value: Int): UserDisclosureMode =
            values().firstOrNull { it.wireValue == value }
                ?: throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Unsupported user disclosure mode wire value: $value"
                )
    }
}

public data class DecodedUserDisclosure(
    public val policy: TransferDisclosurePolicy,
    public val mode: UserDisclosureMode,
    public val digest: Bytes32?,
    public val targetPubKey: ByteArray,
    public val payload: ByteArray,
    public val plaintext: ByteArray?
) {
    public val plaintextText: String?
        get() = plaintext?.decodeToString()
}

public data class TransferDisclosureOptions(
    public val policy: TransferDisclosurePolicy = TransferDisclosurePolicy.ALL_PRIVATE,
    public val mode: UserDisclosureMode = UserDisclosureMode.NONE,
    public val targetPubKey: ByteArray = ByteArray(0)
) {
    init {
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            clairveilRequire(mode == UserDisclosureMode.NONE, ClairveilErrorCode.INVALID_PAYLOAD) {
                "All-private transfers must use user disclosure mode NONE"
            }
            clairveilRequire(targetPubKey.isEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                "All-private transfers must not set a user disclosure target public key"
            }
        } else {
            clairveilRequire(mode != UserDisclosureMode.NONE, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Non-private transfer disclosure requires PUBLIC or RECIPIENT_ENCRYPTED mode"
            }
            when (mode) {
                UserDisclosureMode.PUBLIC -> clairveilRequire(targetPubKey.isEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Public user disclosure must not set a target public key"
                }
                UserDisclosureMode.RECIPIENT_ENCRYPTED -> clairveilRequire(targetPubKey.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Recipient-encrypted user disclosure target public key must be ${Bytes32.SIZE} bytes"
                }
                UserDisclosureMode.NONE -> Unit
            }
        }
    }

    public companion object {
        public fun allPrivate(): TransferDisclosureOptions = TransferDisclosureOptions()

        public fun publicDisclosure(policy: TransferDisclosurePolicy): TransferDisclosureOptions =
            TransferDisclosureOptions(policy = policy, mode = UserDisclosureMode.PUBLIC)

        public fun recipientEncrypted(
            policy: TransferDisclosurePolicy,
            targetPubKey: ByteArray
        ): TransferDisclosureOptions = TransferDisclosureOptions(
            policy = policy,
            mode = UserDisclosureMode.RECIPIENT_ENCRYPTED,
            targetPubKey = targetPubKey
        )
    }
}

public data class TransferPayload(
    public val version: String = ClairveilProtocol.TRANSFER_PAYLOAD_VERSION,
    public val creator: String = "",
    public val chainId: String = "clairveil-local-1",
    public val expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
    public val root: Bytes32,
    public val assetId: AssetId? = null,
    public val inputs: List<TransferInput>,
    public val outputs: List<TransferOutput>,
    public val userDisclosure: DisclosurePayload? = null,
    public val auditDisclosure: DisclosurePayload? = null,
    public val userPrivacyPolicy: Int = 0,
    public val userDisclosureMode: Int = 0,
    public val preparedUserDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
    public val preparedAuditDisclosure: PreparedDisclosure = PreparedDisclosure(digest = Bytes32.from(ByteArray(Bytes32.SIZE))),
    public val preparedSelfViewDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
    public val userDisclosureBlinding: ByteArray = ByteArray(0),
    public val fullDisclosureBlinding: ByteArray = ByteArray(0),
    public val ownerSignature: ByteArray = ByteArray(0),
    public val viewTags: List<ByteArray> = outputs.mapNotNull { output ->
        output.viewTag.takeIf { it.isNotEmpty() }
    }
) {
    init {
        clairveilRequire(version == ClairveilProtocol.TRANSFER_PAYLOAD_VERSION, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported transfer payload version $version"
        }
        clairveilRequire(inputs.size in 1..2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload must contain one or two inputs"
        }
        clairveilRequire(outputs.size in 1..2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload must contain one or two outputs"
        }
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload chainId must not be blank"
        }
        clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload expiresAtUnix must be positive"
        }
        clairveilRequire(viewTags.isEmpty() || viewTags.size == outputs.size, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload view tags must be empty or aligned with outputs"
        }
        clairveilRequire(viewTags.all { it.size == ClairveilProtocol.VIEW_TAG_LENGTH }, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload view tags must be ${ClairveilProtocol.VIEW_TAG_LENGTH} bytes"
        }
    }

    public fun payloadHash(): Bytes32 = PayloadHasher.hashTransfer(this)
}

public data class WithdrawPayload(
    public val version: String = ClairveilProtocol.WITHDRAW_PAYLOAD_VERSION,
    public val root: Bytes32,
    public val input: TransferInput,
    public val transparentRecipient: String,
    public val disclosure: DisclosurePayload? = null,
    public val assetDenom: String = input.assetId.value,
    public val chainId: String = "clairveil-local-1",
    public val expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
    public val recipientBytes: ByteArray = ByteArray(0),
    public val spendNoteHashSignature: ByteArray = ByteArray(0),
    public val newNoteCommitment: ByteArray = ByteArray(0),
    public val encryptedNote: ByteArray = ByteArray(0)
) {
    init {
        clairveilRequire(version == ClairveilProtocol.WITHDRAW_PAYLOAD_VERSION, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported withdraw payload version $version"
        }
        clairveilRequire(transparentRecipient.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transparent recipient must not be blank"
        }
    }

    public fun payloadHash(): Bytes32 = PayloadHasher.hashWithdraw(this)
}

public object PayloadHasher {
    public fun hashTransfer(payload: TransferPayload): Bytes32 {
        return PreparedTransferPayload.fromTransferPayload(payload).payloadHashBytes()
    }

    public fun hashWithdraw(payload: WithdrawPayload): Bytes32 {
        return Bytes32.from(CryptoPrimitives.sha256(withdrawProverHashSource(payload).encodeToByteArray()))
    }

    public fun finalWithdrawPayloadHash(
        payload: WithdrawPayload,
        proofBytes: ByteArray
    ): Bytes32 = Bytes32.fromHex(
        PreparedWithdrawPayload.fromWithdrawPayload(
            payload = payload,
            proofBytes = proofBytes
        ).payloadHash
    )

    public fun disclosureDigest(
        assetId: AssetId,
        amount: BaseUnits,
        recipient: String,
        memo: String?
    ): Bytes32 {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeUTF(assetId.value)
            data.writeUTF(amount.value.toString())
            data.writeUTF(recipient)
            data.writeBoolean(memo != null)
            if (memo != null) data.writeUTF(memo)
        }
        return Bytes32.from(CryptoPrimitives.sha256(domain("clairveil/disclosure/v1"), out.toByteArray()))
    }

    internal fun transferHashSource(payload: TransferPayload): String = buildString {
        fun write(value: String) {
            append(value)
            append('\n')
        }
        fun writeSlice(values: List<String>) {
            write(values.size.toString())
            values.forEach(::write)
        }
        fun writeIntSlice(values: List<Int>) {
            write(values.size.toString())
            values.forEach { write(it.toString()) }
        }

        val assetIdHex = GoClairveilCompat.canonicalHex(payload.assetField())
        write(payload.version)
        write(payload.creator)
        write(payload.root.toHex())
        write(assetIdHex)
        write(payload.userPrivacyPolicy.toString())
        write(payload.userDisclosureMode.toString())
        write(payload.preparedUserDisclosure.digest?.toHex().orEmpty())
        write(Hex.encode(payload.preparedUserDisclosure.targetPubKey))
        write(Hex.encode(payload.preparedUserDisclosure.payload))
        write(payload.preparedAuditDisclosure.digest?.toHex().orEmpty())
        write(Hex.encode(payload.preparedAuditDisclosure.targetPubKey))
        write(Hex.encode(payload.preparedAuditDisclosure.payload))
        write(payload.preparedSelfViewDisclosure.digest?.toHex().orEmpty())
        write(Hex.encode(payload.preparedSelfViewDisclosure.payload))
        write(payload.inputs.size.toString())
        payload.inputs.forEach { input ->
            val note = input.note ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Prepared transfer input is missing its note witness")
            write(input.amount.value.toString())
            write(GoClairveilCompat.canonicalHex(note.randomness))
            write(GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)))
            write(GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)))
            writeSlice(input.merklePath.siblings.map { it.toHex() })
            writeIntSlice(input.merklePath.helpers())
            write(Hex.encode(input.noteHashSignature))
            write(input.nullifier.toHex())
        }
        write(payload.outputs.size.toString())
        payload.outputs.forEach { output ->
            write(output.note.amount.value.toString())
            write(GoClairveilCompat.canonicalHex(output.note.randomness))
            write(GoClairveilCompat.encodePointHex(EdwardsPoint(output.note.receiverSpendPubKeyX, output.note.receiverSpendPubKeyY)))
            write(GoClairveilCompat.encodePointHex(EdwardsPoint(output.note.receiverViewPubKeyX, output.note.receiverViewPubKeyY)))
            write(output.commitment.toHex())
        }
        writeSlice(payload.outputs.map { Hex.encode(it.encryptedNote.toByteArray()) })
        writeSlice(payload.viewTags.map { Hex.encode(it) })
    }

    internal fun withdrawProverHashSource(payload: WithdrawPayload): String = buildString {
        fun write(value: String) {
            append(value)
            append('\n')
        }
        fun writeSlice(values: List<String>) {
            write(values.size.toString())
            values.forEach(::write)
        }
        fun writeIntSlice(values: List<Int>) {
            write(values.size.toString())
            values.forEach { write(it.toString()) }
        }
        val note = payload.input.note
            ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Prepared withdraw input is missing its note witness")
        write(payload.version)
        write(payload.root.toHex())
        write(payload.input.nullifier.toHex())
        write(payload.input.amount.value.toString())
        write(payload.assetDenom)
        write(GoClairveilCompat.canonicalHex(note.assetField))
        write(payload.transparentRecipient)
        write(Hex.encode(payload.effectiveRecipientBytes()))
        write(payload.chainId)
        write(payload.expiresAtUnix.toString())
        write(GoClairveilCompat.canonicalHex(note.randomness))
        write(GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)))
        write(GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)))
        writeSlice(payload.input.merklePath.siblings.map { it.toHex() })
        writeIntSlice(payload.input.merklePath.helpers())
        write(Hex.encode(payload.spendNoteHashSignature))
    }

    private fun writeInput(data: DataOutputStream, input: TransferInput) {
        data.writeUTF(input.assetId.value)
        data.writeUTF(input.amount.value.toString())
        data.write(input.commitment.toByteArray())
        data.write(input.nullifier.toByteArray())
        data.write(input.merklePath.root.toByteArray())
        data.writeLong(input.merklePath.leafIndex)
        data.writeInt(input.merklePath.siblings.size)
        input.merklePath.siblings.forEach { data.write(it.toByteArray()) }
    }

    private fun writeOutput(data: DataOutputStream, output: TransferOutput) {
        data.writeUTF(output.note.assetId.value)
        data.writeUTF(output.note.amount.value.toString())
        data.write(output.commitment.toByteArray())
        val encrypted = output.encryptedNote.toByteArray()
        data.writeInt(encrypted.size)
        data.write(encrypted)
    }

    private fun writeDisclosure(data: DataOutputStream, disclosure: DisclosurePayload?) {
        data.writeBoolean(disclosure != null)
        if (disclosure != null) {
            data.writeUTF(disclosure.version)
            data.writeUTF(disclosure.assetId.value)
            data.writeUTF(disclosure.amount.value.toString())
            data.writeUTF(disclosure.recipient)
            data.writeBoolean(disclosure.memo != null)
            if (disclosure.memo != null) data.writeUTF(disclosure.memo)
            data.write(disclosure.digest.toByteArray())
        }
    }

    private fun TransferPayload.assetField(): java.math.BigInteger =
        inputs.firstOrNull()?.note?.assetField
            ?: outputs.firstOrNull()?.note?.assetField
            ?: assetId?.let { GoClairveilCompat.hashString(it.value) }
            ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Transfer payload is missing an asset id")

    internal fun MerklePath.helpers(): List<Int> =
        pathHelper.takeIf { it.isNotEmpty() }
            ?: List(siblings.size) { depth -> ((leafIndex ushr depth) and 1L).toInt() }

    internal fun WithdrawPayload.effectiveRecipientBytes(): ByteArray =
        recipientBytes.takeIf { it.isNotEmpty() } ?: Bech32.decode(transparentRecipient).second
}

internal fun WithdrawPayload.protocolNewNoteCommitment(): ByteArray {
    val commitment = newNoteCommitment.takeIf { it.isNotEmpty() } ?: ByteArray(Bytes32.SIZE)
    clairveilRequire(commitment.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
        "Withdraw new note commitment must be ${Bytes32.SIZE} bytes, got ${commitment.size}"
    }
    return commitment.copyOf()
}

internal fun WithdrawPayload.protocolEncryptedNote(): ByteArray =
    encryptedNote.takeIf { it.isNotEmpty() }?.copyOf() ?: ByteArray(Bytes32.SIZE)
