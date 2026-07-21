package io.clairveil.core

import java.io.ByteArrayOutputStream
import java.math.BigInteger

internal enum class BatchVectorKindV1(
    val wireValue: String,
    val capacity: Int
) {
    NULLIFIER("nullifier", ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS),
    COMMITMENT("commitment", ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS),
    USER_DISCLOSURE("user_disclosure", ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS),
    FULL_DISCLOSURE("full_disclosure", ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS)
}

internal data class BatchTransferEffectV1(
    val root: Bytes32,
    val nullifiers: List<Bytes32>,
    val outputs: List<BatchTransferMessageOutput>,
    val auditKeyId: String,
    val auditKeyEpoch: Long,
    val auditDisclosureTargetPubKey: ByteArray,
    val expiresAtUnix: Long
)

internal object BatchTransferContractsV1 {
    private const val CANONICAL_PAYLOAD_FORMAT_VERSION = 1L
    private const val PAYLOAD_DOMAIN = "clairveil.batch-transfer-payload.v1"
    private const val BATCH_TRANSFER_INTENT_DOMAIN = "clairveil.batch-transfer-intent.v1"
    private const val BATCH_CIRCUIT_KIND_DOMAIN = "clairveil.batch-joinsplit-16x32.v1"
    private const val USER_DISCLOSURE_DOMAIN = "clairveil.user-disclosure.v2"
    private const val USER_DISCLOSURE_LEAF_DOMAIN = "clairveil.user-disclosure-leaf.v1"
    private const val FULL_DISCLOSURE_DOMAIN = "clairveil.full-disclosure.v2"
    private const val BATCH_EFFECT_DOMAIN = "clairveil.batch-effect.v1"

    fun canonicalPayloadBytes(effect: BatchTransferEffectV1): ByteArray {
        validateEffect(effect)
        return ByteArrayOutputStream().apply {
            writeUInt32(CANONICAL_PAYLOAD_FORMAT_VERSION)
            writeLengthPrefixed(effect.root.toByteArray())
            writeByteSlice(effect.nullifiers.map { it.toByteArray() })
            writeUInt32(effect.outputs.size.toLong())
            effect.outputs.forEach { output ->
                writeLengthPrefixed(output.commitment.toByteArray())
                writeLengthPrefixed(output.cipherText)
                writeLengthPrefixed(output.viewTag)
                writeUInt32(output.userPrivacyPolicy.toLong())
                writeUInt32(output.userDisclosureMode.toLong())
                writeLengthPrefixed(output.userDisclosureDigest)
                writeLengthPrefixed(output.userDisclosureTargetPubKey)
                writeLengthPrefixed(output.userDisclosurePayload)
                writeLengthPrefixed(output.fullDisclosureDigest)
                writeLengthPrefixed(output.auditDisclosurePayload)
                writeLengthPrefixed(output.selfViewDisclosurePayload)
            }
            writeLengthPrefixed(effect.auditKeyId.encodeToByteArray())
            writeUInt64(effect.auditKeyEpoch)
            writeLengthPrefixed(effect.auditDisclosureTargetPubKey)
            writeUInt64(effect.expiresAtUnix)
        }.toByteArray()
    }

    fun payloadDigest(effect: BatchTransferEffectV1): DigestLimbs {
        val digest = CryptoPrimitives.sha256(PAYLOAD_DOMAIN.encodeToByteArray() + canonicalPayloadBytes(effect))
        return DigestLimbs(
            hi = BigInteger(1, digest.copyOfRange(0, 16)),
            lo = BigInteger(1, digest.copyOfRange(16, 32))
        )
    }

    fun vectorRoot(
        kind: BatchVectorKindV1,
        count: Int,
        values: List<BigInteger>
    ): BigInteger {
        clairveilRequire(count in 1..kind.capacity, ClairveilErrorCode.INVALID_PAYLOAD) {
            "${kind.wireValue} vector count must be in 1..${kind.capacity}"
        }
        clairveilRequire(values.size == kind.capacity, ClairveilErrorCode.INVALID_PAYLOAD) {
            "${kind.wireValue} vector must contain exactly ${kind.capacity} values"
        }
        val leafDomain = GoClairveilCompat.domainFieldV1("clairveil.batch-vector.${kind.wireValue}.leaf.v1")
        val nodeDomain = GoClairveilCompat.domainFieldV1("clairveil.batch-vector.${kind.wireValue}.node.v1")
        val rootDomain = GoClairveilCompat.domainFieldV1("clairveil.batch-vector.${kind.wireValue}.root.v1")

        var layer = values.mapIndexed { index, value ->
            requireFieldElement("${kind.wireValue} vector value $index", value)
            val enabled = index < count
            clairveilRequire(enabled || value.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                "${kind.wireValue} vector disabled value $index must be zero"
            }
            clairveilRequire(!enabled || value.signum() != 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                "${kind.wireValue} vector active value $index must be non-zero"
            }
            GoClairveilCompat.mimcHash(
                leafDomain,
                BigInteger.valueOf(index.toLong()),
                if (enabled) BigInteger.ONE else BigInteger.ZERO,
                value
            )
        }

        var level = 0
        while (layer.size > 1) {
            layer = layer.chunked(2).map { pair ->
                GoClairveilCompat.mimcHash(nodeDomain, BigInteger.valueOf(level.toLong()), pair[0], pair[1])
            }
            level += 1
        }

        return GoClairveilCompat.mimcHash(
            rootDomain,
            BigInteger.valueOf(kind.capacity.toLong()),
            BigInteger.valueOf(count.toLong()),
            layer.single()
        )
    }

    fun userDisclosureVectorRoot(
        count: Int,
        policies: List<Int>,
        rawDigests: List<BigInteger>
    ): BigInteger {
        val capacity = ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS
        clairveilRequire(count in 1..capacity, ClairveilErrorCode.INVALID_PAYLOAD) {
            "user disclosure vector count must be in 1..$capacity"
        }
        clairveilRequire(policies.size == capacity && rawDigests.size == capacity, ClairveilErrorCode.INVALID_PAYLOAD) {
            "user disclosure vector requires exactly $capacity policies and raw digests"
        }
        val leafDomain = GoClairveilCompat.domainFieldV1(USER_DISCLOSURE_LEAF_DOMAIN)
        val values = policies.indices.map { index ->
            val policy = policies[index]
            val raw = rawDigests[index]
            requireFieldElement("user disclosure raw digest $index", raw)
            clairveilRequire(policy in 0..TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue, ClairveilErrorCode.INVALID_PAYLOAD) {
                "user disclosure policy $policy at output $index exceeds 3-bit policy"
            }
            if (index >= count) {
                clairveilRequire(policy == 0 && raw.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "disabled user disclosure output $index must use zero policy and raw digest"
                }
                BigInteger.ZERO
            } else {
                clairveilRequire(policy != 0 || raw.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "all-private output $index must use zero raw user disclosure digest"
                }
                clairveilRequire(policy == 0 || raw.signum() != 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "disclosed output $index must use a non-zero raw user disclosure digest"
                }
                GoClairveilCompat.mimcHash(
                    leafDomain,
                    BigInteger.valueOf(index.toLong()),
                    BigInteger.ONE,
                    BigInteger.valueOf(policy.toLong()),
                    raw
                )
            }
        }
        return vectorRoot(BatchVectorKindV1.USER_DISCLOSURE, count, values)
    }

    fun userDisclosureDigest(
        outputIndex: Int,
        commitment: BigInteger,
        policy: TransferDisclosurePolicy,
        selectedAmount: BigInteger,
        selectedFromSpendX: BigInteger,
        selectedFromSpendY: BigInteger,
        selectedFromViewX: BigInteger,
        selectedFromViewY: BigInteger,
        selectedToSpendX: BigInteger,
        selectedToSpendY: BigInteger,
        selectedToViewX: BigInteger,
        selectedToViewY: BigInteger,
        assetId: BigInteger,
        blinding: BigInteger
    ): BigInteger {
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            clairveilRequire(blinding.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                "all-private disclosure must use zero blinding"
            }
            return BigInteger.ZERO
        }
        requireFieldElement("commitment", commitment)
        requireNonZeroField("user disclosure blinding", blinding)
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.domainFieldV1(USER_DISCLOSURE_DOMAIN),
            BigInteger.valueOf(outputIndex.toLong()),
            commitment,
            BigInteger.valueOf(policy.wireValue.toLong()),
            BigInteger.valueOf(policy.wireValue.toLong()),
            selectedAmount,
            selectedFromSpendX,
            selectedFromSpendY,
            selectedFromViewX,
            selectedFromViewY,
            selectedToSpendX,
            selectedToSpendY,
            selectedToViewX,
            selectedToViewY,
            assetId,
            blinding
        )
    }

    fun fullDisclosureDigest(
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
    ): BigInteger {
        listOf(
            "commitment" to commitment,
            "amount" to amount,
            "asset id" to assetId,
            "sender spend key x" to senderSpendKeyX,
            "sender spend key y" to senderSpendKeyY,
            "sender view key x" to senderViewKeyX,
            "sender view key y" to senderViewKeyY,
            "recipient spend key x" to recipientSpendKeyX,
            "recipient spend key y" to recipientSpendKeyY,
            "recipient view key x" to recipientViewKeyX,
            "recipient view key y" to recipientViewKeyY
        ).forEach { (name, value) -> requireFieldElement(name, value) }
        requireNonZeroField("full disclosure blinding", blinding)
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.domainFieldV1(FULL_DISCLOSURE_DOMAIN),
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
    }

    fun batchTransferIntent(
        chainId: String,
        root: Bytes32,
        inputCount: Int,
        outputCount: Int,
        assetId: BigInteger,
        nullifierRoot: BigInteger,
        commitmentRoot: BigInteger,
        userDisclosureRoot: BigInteger,
        fullDisclosureRoot: BigInteger,
        payloadDigest: DigestLimbs,
        expiresAtUnix: Long
    ): BigInteger {
        validateCounts(inputCount, outputCount)
        listOf(
            "asset id" to assetId,
            "nullifier root" to nullifierRoot,
            "commitment root" to commitmentRoot,
            "user disclosure root" to userDisclosureRoot,
            "full disclosure root" to fullDisclosureRoot,
            "payload digest high" to payloadDigest.hi,
            "payload digest low" to payloadDigest.lo
        ).forEach { (name, value) -> requireFieldElement(name, value) }
        clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "expires_at_unix must be positive"
        }
        val chainDomain = ClairveilIntentV1.chainDomain(chainId)
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.domainFieldV1(BATCH_TRANSFER_INTENT_DOMAIN),
            chainDomain.hi,
            chainDomain.lo,
            GoClairveilCompat.domainFieldV1(BATCH_CIRCUIT_KIND_DOMAIN),
            BigInteger(1, root.toByteArray()),
            BigInteger.valueOf(inputCount.toLong()),
            BigInteger.valueOf(outputCount.toLong()),
            assetId,
            nullifierRoot,
            commitmentRoot,
            userDisclosureRoot,
            fullDisclosureRoot,
            payloadDigest.hi,
            payloadDigest.lo,
            BigInteger.valueOf(expiresAtUnix)
        )
    }

    fun batchEffectId(
        chainDomainHi: BigInteger,
        chainDomainLo: BigInteger,
        merkleRoot: BigInteger,
        inputCount: Int,
        outputCount: Int,
        nullifierRoot: BigInteger,
        commitmentRoot: BigInteger,
        userDisclosureRoot: BigInteger,
        fullDisclosureRoot: BigInteger,
        payloadDigestHi: BigInteger,
        payloadDigestLo: BigInteger,
        expiresAtUnix: Long
    ): Bytes32 {
        validateCounts(inputCount, outputCount)
        val encoded = ByteArrayOutputStream().apply {
            write(BATCH_EFFECT_DOMAIN.encodeToByteArray())
            write(GoClairveilCompat.canonicalBytes(chainDomainHi))
            write(GoClairveilCompat.canonicalBytes(chainDomainLo))
            write(GoClairveilCompat.canonicalBytes(merkleRoot))
            writeUInt32(inputCount.toLong())
            writeUInt32(outputCount.toLong())
            listOf(
                nullifierRoot,
                commitmentRoot,
                userDisclosureRoot,
                fullDisclosureRoot,
                payloadDigestHi,
                payloadDigestLo
            ).forEach { write(GoClairveilCompat.canonicalBytes(it)) }
            writeUInt64(expiresAtUnix)
        }.toByteArray()
        return Bytes32.from(CryptoPrimitives.sha256(encoded))
    }

    private fun validateEffect(effect: BatchTransferEffectV1) {
        validateCounts(effect.nullifiers.size, effect.outputs.size)
        clairveilRequire(effect.auditKeyId.matches(AUDIT_KEY_ID_REGEX), ClairveilErrorCode.INVALID_PAYLOAD) {
            "audit key id must use canonical lowercase ASCII [a-z0-9][a-z0-9._-]*"
        }
        clairveilRequire(effect.auditKeyEpoch > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "batch audit key epoch must be positive"
        }
        clairveilRequire(effect.auditDisclosureTargetPubKey.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
            "batch audit disclosure target pubkey must be ${Bytes32.SIZE} bytes"
        }
        clairveilRequire(effect.expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "batch expires_at_unix must be positive"
        }
    }

    private fun validateCounts(inputCount: Int, outputCount: Int) {
        clairveilRequire(inputCount in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "input count must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS}"
        }
        clairveilRequire(outputCount in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "output count must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS}"
        }
    }

    private fun requireNonZeroField(name: String, value: BigInteger) {
        requireFieldElement(name, value)
        clairveilRequire(value.signum() > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "$name must be non-zero"
        }
    }

    private fun requireFieldElement(name: String, value: BigInteger) {
        clairveilRequire(value.signum() >= 0 && value < GoClairveilCompat.fieldModulus, ClairveilErrorCode.INVALID_PAYLOAD) {
            "$name must be a canonical BN254 field element"
        }
    }

    private val AUDIT_KEY_ID_REGEX = Regex("[a-z0-9][a-z0-9._-]{0,63}")
}

private fun ByteArrayOutputStream.writeLengthPrefixed(bytes: ByteArray) {
    writeUInt32(bytes.size.toLong())
    write(bytes)
}

private fun ByteArrayOutputStream.writeByteSlice(values: List<ByteArray>) {
    writeUInt32(values.size.toLong())
    values.forEach(::writeLengthPrefixed)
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
