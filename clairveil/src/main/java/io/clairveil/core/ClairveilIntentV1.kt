package io.clairveil.core

import java.io.ByteArrayOutputStream
import java.math.BigInteger

internal data class DigestLimbs(
    val hi: BigInteger,
    val lo: BigInteger
)

internal object ClairveilIntentV1 {
    private const val CHAIN_DOMAIN = "clairveil.chain-domain.v1"
    private const val TRANSFER_PAYLOAD_DOMAIN = "clairveil.transfer-payload.v1"
    private const val WITHDRAW_RECIPIENT_DOMAIN = "clairveil.withdraw-recipient.v1"

    private const val TRANSFER_INTENT_DOMAIN = "CLAIRVEIL_TRANSFER_INTENT_V2"
    private const val SPEND_INTENT_DOMAIN = "CLAIRVEIL_SPEND_INTENT_V2"
    private const val NULLIFIER_SET_DOMAIN = "CLAIRVEIL_NULLIFIER_SET_V1"
    private const val COMMITMENT_SET_DOMAIN = "CLAIRVEIL_COMMITMENT_SET_V1"
    private const val JOINSPLIT_DOMAIN = "CLAIRVEIL_JOINSPLIT_2X2_V2"
    private const val SPEND_DOMAIN = "CLAIRVEIL_SPEND_V2"

    private const val USER_DISCLOSURE_DOMAIN = "CLAIRVEIL_USER_DISCLOSURE_V2"
    private const val FULL_DISCLOSURE_DOMAIN = "CLAIRVEIL_FULL_DISCLOSURE_V2"

    fun chainDomain(chainId: String, circuitSetId: String = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID): DigestLimbs {
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "chain id is required"
        }
        clairveilRequire(circuitSetId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "circuit set id is required"
        }
        return sha256Limbs(
            ByteArrayOutputStream().apply {
                write(CHAIN_DOMAIN.encodeToByteArray())
                writeLengthPrefixed(chainId.encodeToByteArray())
                writeLengthPrefixed(circuitSetId.encodeToByteArray())
            }.toByteArray()
        )
    }

    fun withdrawRecipientDigest(recipientBytes: ByteArray): DigestLimbs {
        clairveilRequire(recipientBytes.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "withdraw recipient bytes are required"
        }
        return sha256Limbs(
            ByteArrayOutputStream().apply {
                write(WITHDRAW_RECIPIENT_DOMAIN.encodeToByteArray())
                writeLengthPrefixed(recipientBytes)
            }.toByteArray()
        )
    }

    fun transferPayloadDigest(
        root: Bytes32,
        nullifiers: List<Bytes32>,
        commitments: List<Bytes32>,
        cipherTexts: List<ByteArray>,
        viewTags: List<ByteArray>,
        userPrivacyPolicy: Int,
        userDisclosureMode: Int,
        preparedUserDisclosure: PreparedDisclosure,
        preparedAuditDisclosure: PreparedDisclosure,
        preparedSelfViewDisclosure: PreparedDisclosure,
        expiresAtUnix: Long
    ): DigestLimbs {
        clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "expires_at_unix must be positive"
        }
        val canonical = ByteArrayOutputStream().apply {
            writeUInt32(1)
            writeLengthPrefixed(root.toByteArray())
            writeByteSlice(nullifiers.map { it.toByteArray() })
            writeByteSlice(commitments.map { it.toByteArray() })
            writeByteSlice(cipherTexts)
            writeByteSlice(viewTags)
            writeUInt32(userPrivacyPolicy.toLong())
            writeUInt32(userDisclosureMode.toLong())
            listOf(
                preparedUserDisclosure.digest?.toByteArray() ?: ByteArray(0),
                preparedUserDisclosure.targetPubKey,
                preparedUserDisclosure.payload,
                preparedAuditDisclosure.digest?.toByteArray() ?: ByteArray(0),
                preparedAuditDisclosure.targetPubKey,
                preparedAuditDisclosure.payload,
                preparedSelfViewDisclosure.digest?.toByteArray() ?: ByteArray(0),
                preparedSelfViewDisclosure.payload
            ).forEach { bytes -> writeLengthPrefixed(bytes) }
            writeUInt64(expiresAtUnix)
        }.toByteArray()
        return sha256Limbs(TRANSFER_PAYLOAD_DOMAIN.encodeToByteArray() + canonical)
    }

    fun transferIntent(
        chainId: String,
        merkleRoot: Bytes32,
        assetId: BigInteger,
        nullifiers: List<Bytes32>,
        commitments: List<Bytes32>,
        userDisclosureDigest: Bytes32?,
        fullDisclosureDigest: Bytes32,
        payloadDigest: DigestLimbs,
        expiresAtUnix: Long
    ): BigInteger {
        clairveilRequire(nullifiers.size == 2 && commitments.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer intent v2 requires exactly two nullifiers and two commitments"
        }
        val chain = chainDomain(chainId)
        val nullifierDigest = orderedSetDigest(NULLIFIER_SET_DOMAIN, nullifiers.map { BigInteger(1, it.toByteArray()) })
        val commitmentDigest = orderedSetDigest(COMMITMENT_SET_DOMAIN, commitments.map { BigInteger(1, it.toByteArray()) })
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.hashString(TRANSFER_INTENT_DOMAIN),
            chain.hi,
            chain.lo,
            GoClairveilCompat.hashString(JOINSPLIT_DOMAIN),
            BigInteger(1, merkleRoot.toByteArray()),
            BigInteger.valueOf(2),
            BigInteger.valueOf(2),
            assetId,
            nullifierDigest,
            commitmentDigest,
            userDisclosureDigest?.let { BigInteger(1, it.toByteArray()) } ?: BigInteger.ZERO,
            BigInteger(1, fullDisclosureDigest.toByteArray()),
            payloadDigest.hi,
            payloadDigest.lo,
            BigInteger.valueOf(expiresAtUnix)
        )
    }

    fun spendIntent(
        chainId: String,
        merkleRoot: Bytes32,
        nullifier: Bytes32,
        amount: BigInteger,
        assetId: BigInteger,
        recipientBytes: ByteArray,
        expiresAtUnix: Long
    ): BigInteger {
        val chain = chainDomain(chainId)
        val recipient = withdrawRecipientDigest(recipientBytes)
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.hashString(SPEND_INTENT_DOMAIN),
            chain.hi,
            chain.lo,
            GoClairveilCompat.hashString(SPEND_DOMAIN),
            BigInteger(1, merkleRoot.toByteArray()),
            BigInteger(1, nullifier.toByteArray()),
            amount,
            assetId,
            recipient.hi,
            recipient.lo,
            BigInteger.valueOf(expiresAtUnix)
        )
    }

    fun userDisclosureDigest(
        outputIndex: Int,
        commitment: Bytes32,
        policy: TransferDisclosurePolicy,
        outputNote: ClairveilNote,
        fromNote: ClairveilNote,
        blinding: BigInteger
    ): BigInteger {
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            return BigInteger.ZERO
        }
        return userDisclosureDigestRaw(
            outputIndex = outputIndex,
            commitment = BigInteger(1, commitment.toByteArray()),
            policy = policy,
            selectedAmount = if (policy.disclosesAmount) outputNote.amount.value else BigInteger.ZERO,
            selectedAssetId = if (policy.disclosesAmount) outputNote.assetField else BigInteger.ZERO,
            selectedFromSpendX = if (policy.disclosesFrom) fromNote.receiverSpendPubKeyX else BigInteger.ZERO,
            selectedFromSpendY = if (policy.disclosesFrom) fromNote.receiverSpendPubKeyY else BigInteger.ZERO,
            selectedFromViewX = if (policy.disclosesFrom) fromNote.receiverViewPubKeyX else BigInteger.ZERO,
            selectedFromViewY = if (policy.disclosesFrom) fromNote.receiverViewPubKeyY else BigInteger.ZERO,
            selectedToSpendX = if (policy.disclosesTo) outputNote.receiverSpendPubKeyX else BigInteger.ZERO,
            selectedToSpendY = if (policy.disclosesTo) outputNote.receiverSpendPubKeyY else BigInteger.ZERO,
            selectedToViewX = if (policy.disclosesTo) outputNote.receiverViewPubKeyX else BigInteger.ZERO,
            selectedToViewY = if (policy.disclosesTo) outputNote.receiverViewPubKeyY else BigInteger.ZERO,
            blinding = blinding
        )
    }

    fun userDisclosureDigestRaw(
        outputIndex: Int,
        commitment: BigInteger,
        policy: TransferDisclosurePolicy,
        selectedAmount: BigInteger,
        selectedAssetId: BigInteger,
        selectedFromSpendX: BigInteger,
        selectedFromSpendY: BigInteger,
        selectedFromViewX: BigInteger,
        selectedFromViewY: BigInteger,
        selectedToSpendX: BigInteger,
        selectedToSpendY: BigInteger,
        selectedToViewX: BigInteger,
        selectedToViewY: BigInteger,
        blinding: BigInteger
    ): BigInteger {
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            return BigInteger.ZERO
        }
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.hashString(USER_DISCLOSURE_DOMAIN),
            BigInteger.valueOf(policy.wireValue.toLong()),
            BigInteger.valueOf(outputIndex.toLong()),
            commitment,
            selectedAmount,
            selectedAssetId,
            selectedFromSpendX,
            selectedFromSpendY,
            selectedFromViewX,
            selectedFromViewY,
            selectedToSpendX,
            selectedToSpendY,
            selectedToViewX,
            selectedToViewY,
            blinding
        )
    }

    fun fullDisclosureDigest(
        marker: Int,
        outputIndex: Int,
        commitment: Bytes32,
        outputNote: ClairveilNote,
        fromNote: ClairveilNote,
        blinding: BigInteger
    ): BigInteger =
        fullDisclosureDigestRaw(
            marker = marker,
            outputIndex = outputIndex,
            commitment = BigInteger(1, commitment.toByteArray()),
            amount = outputNote.amount.value,
            assetId = outputNote.assetField,
            senderSpendKeyX = fromNote.receiverSpendPubKeyX,
            senderSpendKeyY = fromNote.receiverSpendPubKeyY,
            senderViewKeyX = fromNote.receiverViewPubKeyX,
            senderViewKeyY = fromNote.receiverViewPubKeyY,
            recipientSpendKeyX = outputNote.receiverSpendPubKeyX,
            recipientSpendKeyY = outputNote.receiverSpendPubKeyY,
            recipientViewKeyX = outputNote.receiverViewPubKeyX,
            recipientViewKeyY = outputNote.receiverViewPubKeyY,
            blinding = blinding
        )

    fun fullDisclosureDigestRaw(
        marker: Int,
        outputIndex: Int,
        commitment: BigInteger,
        amount: BigInteger,
        assetId: BigInteger,
        senderSpendKeyX: BigInteger,
        senderSpendKeyY: BigInteger,
        senderViewKeyX: BigInteger,
        senderViewKeyY: BigInteger,
        recipientSpendKeyX: BigInteger,
        recipientSpendKeyY: BigInteger,
        recipientViewKeyX: BigInteger,
        recipientViewKeyY: BigInteger,
        blinding: BigInteger
    ): BigInteger =
        GoClairveilCompat.mimcHash(
            GoClairveilCompat.hashString(FULL_DISCLOSURE_DOMAIN),
            BigInteger.valueOf(marker.toLong()),
            BigInteger.valueOf(outputIndex.toLong()),
            commitment,
            amount,
            assetId,
            senderSpendKeyX,
            senderSpendKeyY,
            senderViewKeyX,
            senderViewKeyY,
            recipientSpendKeyX,
            recipientSpendKeyY,
            recipientViewKeyX,
            recipientViewKeyY,
            blinding
        )

    private fun orderedSetDigest(domain: String, values: List<BigInteger>): BigInteger =
        GoClairveilCompat.mimcHash(
            GoClairveilCompat.hashString(domain),
            BigInteger.valueOf(values.size.toLong()),
            *values.toTypedArray()
        )

    private fun sha256Limbs(bytes: ByteArray): DigestLimbs {
        val digest = CryptoPrimitives.sha256(bytes)
        return DigestLimbs(
            hi = BigInteger(1, digest.copyOfRange(0, 16)),
            lo = BigInteger(1, digest.copyOfRange(16, 32))
        )
    }

    private fun ByteArrayOutputStream.writeLengthPrefixed(bytes: ByteArray) {
        writeUInt32(bytes.size.toLong())
        write(bytes)
    }

    private fun ByteArrayOutputStream.writeByteSlice(values: List<ByteArray>) {
        writeUInt32(values.size.toLong())
        values.forEach { bytes -> writeLengthPrefixed(bytes) }
    }

    private fun ByteArrayOutputStream.writeUInt32(value: Long) {
        clairveilRequire(value in 0..0xffff_ffffL, ClairveilErrorCode.INVALID_PAYLOAD) {
            "uint32 value out of range: $value"
        }
        write(byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()))
    }

    private fun ByteArrayOutputStream.writeUInt64(value: Long) {
        clairveilRequire(value >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "uint64 value out of range: $value"
        }
        write(
            byteArrayOf(
                (value ushr 56).toByte(),
                (value ushr 48).toByte(),
                (value ushr 40).toByte(),
                (value ushr 32).toByte(),
                (value ushr 24).toByte(),
                (value ushr 16).toByte(),
                (value ushr 8).toByte(),
                value.toByte()
            )
        )
    }
}
