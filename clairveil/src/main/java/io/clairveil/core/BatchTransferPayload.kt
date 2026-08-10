package io.clairveil.core

import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

public enum class BatchTransferOutputKind(public val wireValue: String) {
    PAYMENT("payment"),
    CHANGE("change"),
    PADDING("padding")
}

public enum class BatchTransferOutputMode(public val wireValue: String) {
    COMPACT("compact"),
    EXACT32("exact32")
}

public data class BatchTransferMessageOutput(
    public val commitment: Bytes32,
    public val cipherText: ByteArray,
    public val viewTag: ByteArray,
    public val userPrivacyPolicy: Int = 0,
    public val userDisclosureMode: Int = 0,
    public val userDisclosureDigest: ByteArray = ByteArray(0),
    public val userDisclosureTargetPubKey: ByteArray = ByteArray(0),
    public val userDisclosurePayload: ByteArray = ByteArray(0),
    public val fullDisclosureDigest: ByteArray,
    public val auditDisclosurePayload: ByteArray,
    public val selfViewDisclosurePayload: ByteArray = ByteArray(0)
) {
    init {
        clairveilRequire(
            FixedPayloadV1.tryUnwrapEncryptedEnvelope(cipherText, EncryptedEnvelopeKindV1.TRANSFER_NOTE) != null,
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Batch transfer output ciphertext must be a canonical transfer-note envelope"
        }
        clairveilRequire(viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output view tag must be ${ClairveilProtocol.VIEW_TAG_LENGTH} bytes"
        }
        clairveilRequire(userDisclosureDigest.isEmpty() || userDisclosureDigest.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output user disclosure digest must be empty or ${Bytes32.SIZE} bytes"
        }
        clairveilRequire(userDisclosureTargetPubKey.isEmpty() || userDisclosureTargetPubKey.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output user disclosure target pubkey must be empty or ${Bytes32.SIZE} bytes"
        }
        clairveilRequire(
            userDisclosurePayload.isEmpty() ||
                FixedPayloadV1.isDisclosurePlaintextV1(userDisclosurePayload) ||
                FixedPayloadV1.tryUnwrapEncryptedEnvelope(userDisclosurePayload, EncryptedEnvelopeKindV1.USER_DISCLOSURE) != null,
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Batch transfer output user disclosure payload must be empty, fixed plaintext, or a user-disclosure envelope"
        }
        clairveilRequire(fullDisclosureDigest.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output full disclosure digest must be ${Bytes32.SIZE} bytes"
        }
        clairveilRequire(
            FixedPayloadV1.tryUnwrapEncryptedEnvelope(auditDisclosurePayload, EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE) != null,
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Batch transfer output audit disclosure payload must be a canonical audit-disclosure envelope"
        }
        clairveilRequire(
            selfViewDisclosurePayload.isEmpty() ||
                FixedPayloadV1.tryUnwrapEncryptedEnvelope(selfViewDisclosurePayload, EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE) != null,
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Batch transfer output self-view disclosure payload must be empty or a canonical self-view envelope"
        }
        if (userPrivacyPolicy == TransferDisclosurePolicy.ALL_PRIVATE.wireValue) {
            clairveilRequire(
                userDisclosureMode == UserDisclosureMode.NONE.wireValue &&
                    userDisclosureDigest.isEmpty() &&
                    userDisclosureTargetPubKey.isEmpty() &&
                    userDisclosurePayload.isEmpty(),
                ClairveilErrorCode.INVALID_PAYLOAD
            ) {
                "All-private batch transfer output must use empty user disclosure fields"
            }
        } else {
            clairveilRequire(userDisclosureMode != UserDisclosureMode.NONE.wireValue, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Disclosed batch transfer output must use public or recipient-encrypted mode"
            }
            clairveilRequire(userDisclosureDigest.size == Bytes32.SIZE && userDisclosurePayload.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                "Disclosed batch transfer output must include user disclosure digest and payload"
            }
            if (userDisclosureMode == UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue) {
                clairveilRequire(userDisclosureTargetPubKey.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Recipient-encrypted batch transfer output must include a target public key"
                }
            }
        }
    }

    internal fun toJsonObject(): JSONObject =
        JSONObject()
            .put("commitment", b64(commitment.toByteArray()))
            .put("ciphertext", b64(cipherText))
            .put("view_tag", b64(viewTag))
            .putIfNonZero("user_privacy_policy", userPrivacyPolicy)
            .putIfNonZero("user_disclosure_mode", userDisclosureMode)
            .putIfNotEmpty("user_disclosure_digest", userDisclosureDigest)
            .putIfNotEmpty("user_disclosure_target_pubkey", userDisclosureTargetPubKey)
            .putIfNotEmpty("user_disclosure_payload", userDisclosurePayload)
            .put("full_disclosure_digest", b64(fullDisclosureDigest))
            .put("audit_disclosure_payload", b64(auditDisclosurePayload))
            .putIfNotEmpty("self_view_disclosure_payload", selfViewDisclosurePayload)
}

public data class PreparedBatchTransferInput(
    public val note: ClairveilNote,
    public val merklePath: List<String>,
    public val merklePathHelper: List<Int>,
    public val nullifier: Bytes32
) {
    internal fun toJsonObject(): JSONObject =
        JSONObject()
            .put("note", note.toGoJsonObject())
            .put("merkle_path", JSONArray(merklePath))
            .put("merkle_path_helper", JSONArray(merklePathHelper))
            .put("nullifier", b64(nullifier.toByteArray()))
}

public data class PreparedBatchTransferOutput(
    public val kind: BatchTransferOutputKind,
    public val note: ClairveilNote,
    public val privacyPolicy: Int,
    public val disclosureMode: Int,
    public val disclosureTargetPubKey: ByteArray = ByteArray(0),
    public val userDisclosureBlinding: BigInteger,
    public val fullDisclosureBlinding: BigInteger
) {
    internal fun toJsonObject(): JSONObject =
        JSONObject()
            .put("kind", kind.wireValue)
            .put("note", note.toGoJsonObject())
            .put("privacy_policy", privacyPolicy)
            .put("disclosure_mode", disclosureMode)
            .putIfNotEmpty("disclosure_target_pubkey", disclosureTargetPubKey)
            .put("user_disclosure_blinding", userDisclosureBlinding)
            .put("full_disclosure_blinding", fullDisclosureBlinding)
}

public data class PreparedBatchTransferPayload(
    public val version: String = ClairveilProtocol.BATCH_TRANSFER_PAYLOAD_VERSION,
    public val circuitSetId: String = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID,
    public val creator: String = "",
    public val chainId: String,
    public val expiresAtUnix: Long,
    public val root: Bytes32,
    public val assetId: BigInteger,
    public val inputs: List<PreparedBatchTransferInput>,
    public val outputs: List<PreparedBatchTransferOutput>,
    public val messageOutputs: List<BatchTransferMessageOutput>,
    public val auditKeyId: String,
    public val auditKeyEpoch: Long,
    public val auditDisclosureTargetPubKey: ByteArray,
    public val nullifierRoot: BigInteger = BigInteger.ZERO,
    public val commitmentRoot: BigInteger = BigInteger.ZERO,
    public val userDisclosureRoot: BigInteger = BigInteger.ZERO,
    public val fullDisclosureRoot: BigInteger = BigInteger.ZERO,
    public val payloadDigestHi: BigInteger = BigInteger.ZERO,
    public val payloadDigestLo: BigInteger = BigInteger.ZERO,
    public val expectedIntent: BigInteger = BigInteger.ZERO,
    public val ownerSignature: ByteArray = ByteArray(0),
    public val payloadHash: String = computePayloadHash(
        version = version,
        circuitSetId = circuitSetId,
        chainId = chainId,
        expiresAtUnix = expiresAtUnix,
        root = root,
        assetId = assetId,
        inputs = inputs,
        outputs = outputs,
        messageOutputs = messageOutputs,
        auditKeyId = auditKeyId,
        auditKeyEpoch = auditKeyEpoch,
        auditDisclosureTargetPubKey = auditDisclosureTargetPubKey,
        nullifierRoot = nullifierRoot,
        commitmentRoot = commitmentRoot,
        userDisclosureRoot = userDisclosureRoot,
        fullDisclosureRoot = fullDisclosureRoot,
        payloadDigestHi = payloadDigestHi,
        payloadDigestLo = payloadDigestLo,
        expectedIntent = expectedIntent,
        ownerSignature = ownerSignature
    )
) {
    init {
        clairveilRequire(version == ClairveilProtocol.BATCH_TRANSFER_PAYLOAD_VERSION, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported batch transfer payload version $version"
        }
        clairveilRequire(circuitSetId == ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported batch transfer circuit set $circuitSetId"
        }
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer chainId must not be blank"
        }
        clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer expiresAtUnix must be positive"
        }
        clairveilRequire(inputs.size in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer inputs must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS}"
        }
        clairveilRequire(outputs.size in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer outputs must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS}"
        }
        clairveilRequire(messageOutputs.size == outputs.size, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer message outputs must align with outputs"
        }
        clairveilRequire(auditKeyId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer auditKeyId must not be blank"
        }
        clairveilRequire(auditKeyEpoch > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer auditKeyEpoch must be positive"
        }
        clairveilRequire(auditDisclosureTargetPubKey.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer audit disclosure target pubkey must be ${Bytes32.SIZE} bytes"
        }
    }

    public fun toJson(indentSpaces: Int? = null): String =
        indentSpaces?.let { toJsonObject().toString(it) } ?: toJsonObject().toString()

    internal fun toJsonObject(): JSONObject =
        toJsonObject(includeCreator = true, includePayloadHash = true)

    public fun canonicalPayloadBytes(): ByteArray =
        BatchTransferContractsV1.canonicalPayloadBytes(effect())

    public fun payloadHashBytes(): Bytes32 = Bytes32.fromHex(payloadHash)

    internal fun payloadDigest(): DigestLimbs =
        BatchTransferContractsV1.payloadDigest(effect())

    internal fun effect(): BatchTransferEffectV1 =
        BatchTransferEffectV1(
            root = root,
            nullifiers = inputs.map { it.nullifier },
            outputs = messageOutputs,
            auditKeyId = auditKeyId,
            auditKeyEpoch = auditKeyEpoch,
            auditDisclosureTargetPubKey = auditDisclosureTargetPubKey,
            expiresAtUnix = expiresAtUnix
        )

    private fun toJsonObject(includeCreator: Boolean, includePayloadHash: Boolean): JSONObject {
        val json = JSONObject()
            .put("version", version)
            .put("circuit_set_id", circuitSetId)
            .putIfNotBlank("creator", creator.takeIf { includeCreator }.orEmpty())
            .put("chain_id", chainId)
            .put("expires_at_unix", expiresAtUnix)
            .put("root", b64(root.toByteArray()))
            .put("asset_id", assetId)
            .put("inputs", JSONArray(inputs.map { it.toJsonObject() }))
            .put("outputs", JSONArray(outputs.map { it.toJsonObject() }))
            .put("message_outputs", JSONArray(messageOutputs.map { it.toJsonObject() }))
            .put("audit_key_id", auditKeyId)
            .put("audit_key_epoch", auditKeyEpoch)
            .put("audit_disclosure_target_pubkey", b64(auditDisclosureTargetPubKey))
            .put("nullifier_root", nullifierRoot)
            .put("commitment_root", commitmentRoot)
            .put("user_disclosure_root", userDisclosureRoot)
            .put("full_disclosure_root", fullDisclosureRoot)
            .put("payload_digest_hi", payloadDigestHi)
            .put("payload_digest_lo", payloadDigestLo)
            .put("expected_intent", expectedIntent)
            .put("owner_signature", b64(ownerSignature))
        if (includePayloadHash) json.put("payload_hash", payloadHash)
        return json
    }

    internal fun goPayloadHashJsonSource(): String =
        batchTransferPayloadJson(
            version = version,
            circuitSetId = circuitSetId,
            creator = "",
            chainId = chainId,
            expiresAtUnix = expiresAtUnix,
            root = root,
            assetId = assetId,
            inputs = inputs,
            outputs = outputs,
            messageOutputs = messageOutputs,
            auditKeyId = auditKeyId,
            auditKeyEpoch = auditKeyEpoch,
            auditDisclosureTargetPubKey = auditDisclosureTargetPubKey,
            nullifierRoot = nullifierRoot,
            commitmentRoot = commitmentRoot,
            userDisclosureRoot = userDisclosureRoot,
            fullDisclosureRoot = fullDisclosureRoot,
            payloadDigestHi = payloadDigestHi,
            payloadDigestLo = payloadDigestLo,
            expectedIntent = expectedIntent,
            ownerSignature = ownerSignature,
            payloadHash = ""
        )

    public companion object {
        public fun computePayloadHash(
            version: String,
            circuitSetId: String,
            chainId: String,
            expiresAtUnix: Long,
            root: Bytes32,
            assetId: BigInteger,
            inputs: List<PreparedBatchTransferInput>,
            outputs: List<PreparedBatchTransferOutput>,
            messageOutputs: List<BatchTransferMessageOutput>,
            auditKeyId: String,
            auditKeyEpoch: Long,
            auditDisclosureTargetPubKey: ByteArray,
            nullifierRoot: BigInteger,
            commitmentRoot: BigInteger,
            userDisclosureRoot: BigInteger,
            fullDisclosureRoot: BigInteger,
            payloadDigestHi: BigInteger,
            payloadDigestLo: BigInteger,
            expectedIntent: BigInteger,
            ownerSignature: ByteArray
        ): String {
            val source = batchTransferPayloadJson(
                version = version,
                circuitSetId = circuitSetId,
                creator = "",
                chainId = chainId,
                expiresAtUnix = expiresAtUnix,
                root = root,
                assetId = assetId,
                inputs = inputs,
                outputs = outputs,
                messageOutputs = messageOutputs,
                auditKeyId = auditKeyId,
                auditKeyEpoch = auditKeyEpoch,
                auditDisclosureTargetPubKey = auditDisclosureTargetPubKey,
                nullifierRoot = nullifierRoot,
                commitmentRoot = commitmentRoot,
                userDisclosureRoot = userDisclosureRoot,
                fullDisclosureRoot = fullDisclosureRoot,
                payloadDigestHi = payloadDigestHi,
                payloadDigestLo = payloadDigestLo,
                expectedIntent = expectedIntent,
                ownerSignature = ownerSignature,
                payloadHash = ""
            )
            return Hex.encode(
                CryptoPrimitives.sha256(
                    "clairveil.prepared-batch-transfer.v1".encodeToByteArray() +
                        source.encodeToByteArray()
                )
            )
        }
    }
}

public data class PreparedBatchTransferProof(
    public val version: String = ClairveilProtocol.BATCH_TRANSFER_PROOF_VERSION,
    public val requestPayloadHash: String,
    public val proofBytes: ByteArray,
    public val circuitSetId: String = "",
    public val artifactChecksum: String = ""
) {
    init {
        clairveilRequire(version == ClairveilProtocol.BATCH_TRANSFER_PROOF_VERSION, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported batch transfer proof version $version"
        }
        requireCanonicalBatchHex("request_payload_hash", requestPayloadHash, Bytes32.SIZE)
        clairveilRequire(proofBytes.size == BATCH_TRANSFER_PROOF_SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer proof must be exactly $BATCH_TRANSFER_PROOF_SIZE bytes"
        }
    }

    public companion object {
        public const val BATCH_TRANSFER_PROOF_SIZE: Int = 164
    }
}

private fun ClairveilNote.toGoJsonObject(): JSONObject =
    JSONObject()
        .put("rsx", receiverSpendPubKeyX)
        .put("rsy", receiverSpendPubKeyY)
        .put("rvx", receiverViewPubKeyX)
        .put("rvy", receiverViewPubKeyY)
        .put("am", amount.value)
        .put("as", assetField)
        .put("rn", randomness)
        .put("mm", memo.orEmpty())

private fun b64(value: ByteArray): String = String(Base64.encode(value), Charsets.US_ASCII)

private fun JSONObject.putIfNotEmpty(name: String, value: ByteArray): JSONObject =
    if (value.isEmpty()) this else put(name, b64(value))

private fun JSONObject.putIfNonZero(name: String, value: Int): JSONObject =
    if (value == 0) this else put(name, value)

private fun JSONObject.putIfNotBlank(name: String, value: String): JSONObject =
    if (value.isBlank()) this else put(name, value)

private fun batchTransferPayloadJson(
    version: String,
    circuitSetId: String,
    creator: String,
    chainId: String,
    expiresAtUnix: Long,
    root: Bytes32,
    assetId: BigInteger,
    inputs: List<PreparedBatchTransferInput>,
    outputs: List<PreparedBatchTransferOutput>,
    messageOutputs: List<BatchTransferMessageOutput>,
    auditKeyId: String,
    auditKeyEpoch: Long,
    auditDisclosureTargetPubKey: ByteArray,
    nullifierRoot: BigInteger,
    commitmentRoot: BigInteger,
    userDisclosureRoot: BigInteger,
    fullDisclosureRoot: BigInteger,
    payloadDigestHi: BigInteger,
    payloadDigestLo: BigInteger,
    expectedIntent: BigInteger,
    ownerSignature: ByteArray,
    payloadHash: String
): String = jsonObject {
    field("version", jsonString(version))
    field("circuit_set_id", jsonString(circuitSetId))
    if (creator.isNotEmpty()) field("creator", jsonString(creator))
    field("chain_id", jsonString(chainId))
    field("expires_at_unix", expiresAtUnix.toString())
    field("root", jsonString(b64(root.toByteArray())))
    field("asset_id", assetId.toString())
    field("inputs", jsonArray(inputs.map(::batchInputJson)))
    field("outputs", jsonArray(outputs.map(::batchOutputJson)))
    field("message_outputs", jsonArray(messageOutputs.map(::batchMessageOutputJson)))
    field("audit_key_id", jsonString(auditKeyId))
    field("audit_key_epoch", auditKeyEpoch.toString())
    field("audit_disclosure_target_pubkey", jsonString(b64(auditDisclosureTargetPubKey)))
    field("nullifier_root", nullifierRoot.toString())
    field("commitment_root", commitmentRoot.toString())
    field("user_disclosure_root", userDisclosureRoot.toString())
    field("full_disclosure_root", fullDisclosureRoot.toString())
    field("payload_digest_hi", payloadDigestHi.toString())
    field("payload_digest_lo", payloadDigestLo.toString())
    field("expected_intent", expectedIntent.toString())
    field("owner_signature", jsonString(b64(ownerSignature)))
    field("payload_hash", jsonString(payloadHash))
}

private fun batchInputJson(input: PreparedBatchTransferInput): String = jsonObject {
    field("note", noteJson(input.note))
    field("merkle_path", jsonArray(input.merklePath.map(::jsonString)))
    field("merkle_path_helper", jsonArray(input.merklePathHelper.map { it.toString() }))
    field("nullifier", jsonString(b64(input.nullifier.toByteArray())))
}

private fun batchOutputJson(output: PreparedBatchTransferOutput): String = jsonObject {
    field("kind", jsonString(output.kind.wireValue))
    field("note", noteJson(output.note))
    field("privacy_policy", output.privacyPolicy.toString())
    field("disclosure_mode", output.disclosureMode.toString())
    if (output.disclosureTargetPubKey.isNotEmpty()) {
        field("disclosure_target_pubkey", jsonString(b64(output.disclosureTargetPubKey)))
    }
    field("user_disclosure_blinding", output.userDisclosureBlinding.toString())
    field("full_disclosure_blinding", output.fullDisclosureBlinding.toString())
}

private fun batchMessageOutputJson(output: BatchTransferMessageOutput): String = jsonObject {
    field("commitment", jsonString(b64(output.commitment.toByteArray())))
    field("ciphertext", jsonString(b64(output.cipherText)))
    field("view_tag", jsonString(b64(output.viewTag)))
    if (output.userPrivacyPolicy != 0) field("user_privacy_policy", output.userPrivacyPolicy.toString())
    if (output.userDisclosureMode != 0) field("user_disclosure_mode", output.userDisclosureMode.toString())
    if (output.userDisclosureDigest.isNotEmpty()) field("user_disclosure_digest", jsonString(b64(output.userDisclosureDigest)))
    if (output.userDisclosureTargetPubKey.isNotEmpty()) {
        field("user_disclosure_target_pubkey", jsonString(b64(output.userDisclosureTargetPubKey)))
    }
    if (output.userDisclosurePayload.isNotEmpty()) field("user_disclosure_payload", jsonString(b64(output.userDisclosurePayload)))
    field("full_disclosure_digest", jsonString(b64(output.fullDisclosureDigest)))
    field("audit_disclosure_payload", jsonString(b64(output.auditDisclosurePayload)))
    if (output.selfViewDisclosurePayload.isNotEmpty()) {
        field("self_view_disclosure_payload", jsonString(b64(output.selfViewDisclosurePayload)))
    }
}

private fun noteJson(note: ClairveilNote): String = jsonObject {
    field("rsx", note.receiverSpendPubKeyX.toString())
    field("rsy", note.receiverSpendPubKeyY.toString())
    field("rvx", note.receiverViewPubKeyX.toString())
    field("rvy", note.receiverViewPubKeyY.toString())
    field("am", note.amount.value.toString())
    field("as", note.assetField.toString())
    field("rn", note.randomness.toString())
    field("mm", jsonString(note.memo.orEmpty()))
}

private inline fun jsonObject(build: JsonObjectBuilder.() -> Unit): String =
    JsonObjectBuilder().apply(build).toString()

private class JsonObjectBuilder {
    private val values = mutableListOf<Pair<String, String>>()

    fun field(name: String, rawJsonValue: String) {
        values += name to rawJsonValue
    }

    override fun toString(): String =
        values.joinToString(prefix = "{", postfix = "}") { (name, value) ->
            "${jsonString(name)}:$value"
        }
}

private fun jsonArray(values: List<String>): String = values.joinToString(prefix = "[", postfix = "]")

private fun jsonString(value: String): String = buildString {
    append('"')
    value.forEach { char ->
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> {
                if (char.code < 0x20) {
                    append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
    }
    append('"')
}

private fun requireCanonicalBatchHex(fieldName: String, value: String, expectedSize: Int) {
    val decoded = Hex.decode(value)
    clairveilRequire(decoded.size == expectedSize && value == Hex.encode(decoded), ClairveilErrorCode.INVALID_HEX) {
        "Batch transfer $fieldName must be lowercase canonical $expectedSize-byte hex"
    }
}
