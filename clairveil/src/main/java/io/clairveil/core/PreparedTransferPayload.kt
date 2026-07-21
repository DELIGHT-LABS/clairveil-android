package io.clairveil.core

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

public data class PreparedTransferInput(
    public val amount: String,
    public val randomnessHex: String,
    public val spendPubKeyHex: String,
    public val viewPubKeyHex: String,
    public val merklePath: List<String>,
    public val merklePathHelper: List<Int>,
    public val noteHashSignatureHex: String = "",
    public val nullifierHex: String
) {
    init {
        requireCanonicalUnsignedDecimal("amount", amount)
        requireCanonicalHex("randomness_hex", randomnessHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("spend_pubkey_hex", spendPubKeyHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("view_pubkey_hex", viewPubKeyHex, expectedSize = Bytes32.SIZE)
        clairveilRequire(merklePath.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared transfer merkle_path must not be empty"
        }
        merklePath.forEachIndexed { index, sibling ->
            requireCanonicalHex("merkle_path[$index]", sibling)
        }
        clairveilRequire(merklePathHelper.size == merklePath.size, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared transfer merkle_path_helper must align with merkle_path"
        }
        merklePathHelper.forEachIndexed { index, bit ->
            clairveilRequire(bit == 0 || bit == 1, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Prepared transfer merkle_path_helper[$index] must be 0 or 1"
            }
        }
        requireCanonicalHex("note_hash_signature_hex", noteHashSignatureHex, allowBlank = true)
        requireCanonicalHex("nullifier_hex", nullifierHex, expectedSize = Bytes32.SIZE)
    }
}

public data class PreparedTransferOutput(
    public val amount: String,
    public val randomnessHex: String,
    public val spendPubKeyHex: String,
    public val viewPubKeyHex: String,
    public val commitmentHex: String
) {
    init {
        requireCanonicalUnsignedDecimal("amount", amount)
        requireCanonicalHex("randomness_hex", randomnessHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("spend_pubkey_hex", spendPubKeyHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("view_pubkey_hex", viewPubKeyHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("commitment_hex", commitmentHex, expectedSize = Bytes32.SIZE)
    }
}

public data class PreparedTransferPayload(
    public val version: String,
    public val creator: String,
    public val chainId: String = "",
    public val expiresAtUnix: Long = 0L,
    public val rootHex: String,
    public val assetIdHex: String,
    public val inputs: List<PreparedTransferInput>,
    public val outputs: List<PreparedTransferOutput>,
    public val cipherTextHexes: List<String>,
    public val userPrivacyPolicy: Int,
    public val userDisclosureMode: Int,
    public val userDisclosureDigestHex: String = "",
    public val userDisclosureTargetPubKeyHex: String = "",
    public val userDisclosurePayloadHex: String = "",
    public val auditDisclosureDigestHex: String,
    public val auditDisclosureTargetPubKeyHex: String,
    public val auditDisclosurePayloadHex: String,
    public val selfViewDisclosureDigestHex: String = "",
    public val selfViewDisclosurePayloadHex: String = "",
    public val userDisclosureBlindingHex: String = "",
    public val fullDisclosureBlindingHex: String = "",
    public val ownerSignatureHex: String = "",
    public val viewTagHexes: List<String> = emptyList(),
    public val payloadHash: String = computePayloadHash(
        version = version,
        creator = creator,
        chainId = chainId,
        expiresAtUnix = expiresAtUnix,
        rootHex = rootHex,
        assetIdHex = assetIdHex,
        inputs = inputs,
        outputs = outputs,
        cipherTextHexes = cipherTextHexes,
        userPrivacyPolicy = userPrivacyPolicy,
        userDisclosureMode = userDisclosureMode,
        userDisclosureDigestHex = userDisclosureDigestHex,
        userDisclosureTargetPubKeyHex = userDisclosureTargetPubKeyHex,
        userDisclosurePayloadHex = userDisclosurePayloadHex,
        auditDisclosureDigestHex = auditDisclosureDigestHex,
        auditDisclosureTargetPubKeyHex = auditDisclosureTargetPubKeyHex,
        auditDisclosurePayloadHex = auditDisclosurePayloadHex,
        selfViewDisclosureDigestHex = selfViewDisclosureDigestHex,
        selfViewDisclosurePayloadHex = selfViewDisclosurePayloadHex,
        userDisclosureBlindingHex = userDisclosureBlindingHex,
        fullDisclosureBlindingHex = fullDisclosureBlindingHex,
        ownerSignatureHex = ownerSignatureHex,
        viewTagHexes = viewTagHexes
    )
) {
    init {
        requireSupportedVersion(version)
        requireCanonicalHex("root_hex", rootHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("asset_id_hex", assetIdHex, expectedSize = Bytes32.SIZE)
        clairveilRequire(inputs.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared transfer payload requires exactly 2 inputs"
        }
        clairveilRequire(outputs.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared transfer payload requires exactly 2 outputs"
        }
        clairveilRequire(cipherTextHexes.size == outputs.size, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared transfer payload cipher_text_hexes must align with outputs"
        }
        cipherTextHexes.forEachIndexed { index, value ->
            requireCanonicalHex("cipher_text_hexes[$index]", value)
        }
        requireCanonicalHex("user_disclosure_digest_hex", userDisclosureDigestHex, expectedSize = Bytes32.SIZE, allowBlank = true)
        requireCanonicalHex("user_disclosure_target_pubkey_hex", userDisclosureTargetPubKeyHex, expectedSize = Bytes32.SIZE, allowBlank = true)
        requireCanonicalHex("user_disclosure_payload_hex", userDisclosurePayloadHex, allowBlank = true)
        requireCanonicalHex("audit_disclosure_digest_hex", auditDisclosureDigestHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("audit_disclosure_target_pubkey_hex", auditDisclosureTargetPubKeyHex, expectedSize = Bytes32.SIZE)
        requireCanonicalHex("audit_disclosure_payload_hex", auditDisclosurePayloadHex)
        requireCanonicalHex("self_view_disclosure_digest_hex", selfViewDisclosureDigestHex, expectedSize = Bytes32.SIZE, allowBlank = true)
        requireCanonicalHex("self_view_disclosure_payload_hex", selfViewDisclosurePayloadHex, allowBlank = true)
        requireCanonicalHex("user_disclosure_blinding_hex", userDisclosureBlindingHex, expectedSize = Bytes32.SIZE, allowBlank = true)
        requireCanonicalHex("full_disclosure_blinding_hex", fullDisclosureBlindingHex, expectedSize = Bytes32.SIZE, allowBlank = true)
        requireCanonicalHex("owner_signature_hex", ownerSignatureHex, allowBlank = true)
        viewTagHexes.forEachIndexed { index, value ->
            requireCanonicalHex("view_tag_hexes[$index]", value, expectedSize = ClairveilProtocol.VIEW_TAG_LENGTH)
        }
        validateLegacyVersionRules()
        val decodedPayloadHash = requireCanonicalHex("payload_hash", payloadHash, expectedSize = Bytes32.SIZE)
        clairveilRequire(decodedPayloadHash.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_HEX) {
            "Prepared transfer payload_hash must be ${Bytes32.SIZE} bytes"
        }
    }

    public fun payloadHashBytes(): Bytes32 = Bytes32.fromHex(payloadHash)

    public fun validate(): PreparedTransferPayload {
        clairveilRequire(payloadHash == expectedPayloadHash(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared transfer payload_hash mismatch"
        }
        return this
    }

    public fun expectedPayloadHash(): String = computePayloadHash(
        version = version,
        creator = creator,
        chainId = chainId,
        expiresAtUnix = expiresAtUnix,
        rootHex = rootHex,
        assetIdHex = assetIdHex,
        inputs = inputs,
        outputs = outputs,
        cipherTextHexes = cipherTextHexes,
        userPrivacyPolicy = userPrivacyPolicy,
        userDisclosureMode = userDisclosureMode,
        userDisclosureDigestHex = userDisclosureDigestHex,
        userDisclosureTargetPubKeyHex = userDisclosureTargetPubKeyHex,
        userDisclosurePayloadHex = userDisclosurePayloadHex,
        auditDisclosureDigestHex = auditDisclosureDigestHex,
        auditDisclosureTargetPubKeyHex = auditDisclosureTargetPubKeyHex,
        auditDisclosurePayloadHex = auditDisclosurePayloadHex,
        selfViewDisclosureDigestHex = selfViewDisclosureDigestHex,
        selfViewDisclosurePayloadHex = selfViewDisclosurePayloadHex,
        userDisclosureBlindingHex = userDisclosureBlindingHex,
        fullDisclosureBlindingHex = fullDisclosureBlindingHex,
        ownerSignatureHex = ownerSignatureHex,
        viewTagHexes = viewTagHexes
    )

    public fun toJson(indentSpaces: Int? = null): String {
        val json = toJsonObject()
        return indentSpaces?.let(json::toString) ?: json.toString()
    }

    internal fun toJsonObject(): JSONObject {
        val json = JSONObject()
            .put("version", version)
            .put("creator", creator)
            .put("chain_id", chainId)
            .put("expires_at_unix", expiresAtUnix)
            .put("root_hex", rootHex)
            .put("asset_id_hex", assetIdHex)
            .put(
                "inputs",
                JSONArray(
                    inputs.map { input ->
                        JSONObject()
                            .put("amount", input.amount)
                            .put("randomness_hex", input.randomnessHex)
                            .put("spend_pubkey_hex", input.spendPubKeyHex)
                            .put("view_pubkey_hex", input.viewPubKeyHex)
                            .put("merkle_path", JSONArray(input.merklePath))
                            .put("merkle_path_helper", JSONArray(input.merklePathHelper))
                            .also { if (input.noteHashSignatureHex.isNotEmpty()) it.put("note_hash_signature_hex", input.noteHashSignatureHex) }
                            .put("nullifier_hex", input.nullifierHex)
                    }
                )
            )
            .put(
                "outputs",
                JSONArray(
                    outputs.map { output ->
                        JSONObject()
                            .put("amount", output.amount)
                            .put("randomness_hex", output.randomnessHex)
                            .put("spend_pubkey_hex", output.spendPubKeyHex)
                            .put("view_pubkey_hex", output.viewPubKeyHex)
                            .put("commitment_hex", output.commitmentHex)
                    }
                )
            )
            .put("cipher_text_hexes", JSONArray(cipherTextHexes))
            .put("user_privacy_policy", userPrivacyPolicy)
            .put("user_disclosure_mode", userDisclosureMode)
            .put("audit_disclosure_digest_hex", auditDisclosureDigestHex)
            .put("audit_disclosure_target_pubkey_hex", auditDisclosureTargetPubKeyHex)
            .put("audit_disclosure_payload_hex", auditDisclosurePayloadHex)
            .put("full_disclosure_blinding_hex", fullDisclosureBlindingHex)
            .put("owner_signature_hex", ownerSignatureHex)
            .put("payload_hash", payloadHash)
        if (userDisclosureDigestHex.isNotEmpty()) json.put("user_disclosure_digest_hex", userDisclosureDigestHex)
        if (userDisclosureTargetPubKeyHex.isNotEmpty()) json.put("user_disclosure_target_pubkey_hex", userDisclosureTargetPubKeyHex)
        if (userDisclosurePayloadHex.isNotEmpty()) json.put("user_disclosure_payload_hex", userDisclosurePayloadHex)
        if (selfViewDisclosureDigestHex.isNotEmpty()) json.put("self_view_disclosure_digest_hex", selfViewDisclosureDigestHex)
        if (selfViewDisclosurePayloadHex.isNotEmpty()) json.put("self_view_disclosure_payload_hex", selfViewDisclosurePayloadHex)
        if (userDisclosureBlindingHex.isNotEmpty()) json.put("user_disclosure_blinding_hex", userDisclosureBlindingHex)
        if (includesViewTags(version)) {
            json.put("view_tag_hexes", JSONArray(viewTagHexes))
        }
        return json
    }

    private fun validateLegacyVersionRules() {
        when (version) {
            LEGACY_TRANSFER_PAYLOAD_VERSION_V1 -> {
                clairveilRequire(
                    selfViewDisclosureDigestHex.isEmpty() && selfViewDisclosurePayloadHex.isEmpty(),
                    ClairveilErrorCode.INVALID_PAYLOAD
                ) {
                    "Legacy transfer payload version \"$version\" cannot include self-view disclosure fields; regenerate it with transfer payload version \"${ClairveilProtocol.TRANSFER_PAYLOAD_VERSION}\""
                }
                clairveilRequire(viewTagHexes.isEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Legacy transfer payload version \"$version\" cannot include view_tag_hexes; regenerate it with transfer payload version \"${ClairveilProtocol.TRANSFER_PAYLOAD_VERSION}\""
                }
            }

            LEGACY_TRANSFER_PAYLOAD_VERSION_V2 -> {
                clairveilRequire(viewTagHexes.isEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Legacy transfer payload version \"$version\" cannot include view_tag_hexes; regenerate it with transfer payload version \"${ClairveilProtocol.TRANSFER_PAYLOAD_VERSION}\""
                }
            }

            ClairveilProtocol.TRANSFER_PAYLOAD_VERSION -> {
                clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Prepared transfer payload chain_id is required"
                }
                clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Prepared transfer payload expires_at_unix must be positive"
                }
                clairveilRequire(
                    viewTagHexes.size == outputs.size,
                    ClairveilErrorCode.INVALID_PAYLOAD
                ) {
                    "Prepared transfer payload view_tag_hexes must align with outputs"
                }
                clairveilRequire(fullDisclosureBlindingHex.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Prepared transfer payload full_disclosure_blinding_hex is required"
                }
                clairveilRequire(ownerSignatureHex.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Prepared transfer payload owner_signature_hex is required"
                }
            }
        }
    }

    public companion object {
        public const val LEGACY_TRANSFER_PAYLOAD_VERSION_V1: String = "v1"
        public const val LEGACY_TRANSFER_PAYLOAD_VERSION_V2: String = "v2"
        public const val LEGACY_TRANSFER_PAYLOAD_VERSION_V3: String = "v3"
        public const val LEGACY_TRANSFER_PAYLOAD_VERSION_V4: String = "v4"

        public fun fromTransferPayload(payload: TransferPayload): PreparedTransferPayload {
            val assetField = payload.inputs.firstOrNull()?.note?.assetField
                ?: payload.outputs.firstOrNull()?.note?.assetField
                ?: payload.assetId?.let { GoClairveilCompat.hashString(it.value) }
                ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Transfer payload is missing an asset id")
            return PreparedTransferPayload(
                version = payload.version,
                creator = payload.creator,
                chainId = payload.chainId,
                expiresAtUnix = payload.expiresAtUnix,
                rootHex = payload.root.toHex(),
                assetIdHex = GoClairveilCompat.canonicalHex(assetField),
                inputs = payload.inputs.map { input ->
                    val note = input.note ?: clairveilError(
                        ClairveilErrorCode.INVALID_PAYLOAD,
                        "Prepared transfer input is missing its note witness"
                    )
                    PreparedTransferInput(
                        amount = input.amount.value.toString(),
                        randomnessHex = GoClairveilCompat.canonicalHex(note.randomness),
                        spendPubKeyHex = GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)),
                        viewPubKeyHex = GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)),
                        merklePath = input.merklePath.siblings.map { it.toHex() },
                        merklePathHelper = input.merklePath.pathHelpers(),
                        noteHashSignatureHex = Hex.encode(input.noteHashSignature),
                        nullifierHex = input.nullifier.toHex()
                    )
                },
                outputs = payload.outputs.map { output ->
                    PreparedTransferOutput(
                        amount = output.note.amount.value.toString(),
                        randomnessHex = GoClairveilCompat.canonicalHex(output.note.randomness),
                        spendPubKeyHex = GoClairveilCompat.encodePointHex(EdwardsPoint(output.note.receiverSpendPubKeyX, output.note.receiverSpendPubKeyY)),
                        viewPubKeyHex = GoClairveilCompat.encodePointHex(EdwardsPoint(output.note.receiverViewPubKeyX, output.note.receiverViewPubKeyY)),
                        commitmentHex = output.commitment.toHex()
                    )
                },
                cipherTextHexes = payload.outputs.map { Hex.encode(it.encryptedNote.toByteArray()) },
                userPrivacyPolicy = payload.userPrivacyPolicy,
                userDisclosureMode = payload.userDisclosureMode,
                userDisclosureDigestHex = payload.preparedUserDisclosure.digest?.toHex().orEmpty(),
                userDisclosureTargetPubKeyHex = Hex.encode(payload.preparedUserDisclosure.targetPubKey),
                userDisclosurePayloadHex = Hex.encode(payload.preparedUserDisclosure.payload),
                auditDisclosureDigestHex = payload.preparedAuditDisclosure.digest?.toHex().orEmpty(),
                auditDisclosureTargetPubKeyHex = Hex.encode(payload.preparedAuditDisclosure.targetPubKey),
                auditDisclosurePayloadHex = Hex.encode(payload.preparedAuditDisclosure.payload),
                selfViewDisclosureDigestHex = payload.preparedSelfViewDisclosure.digest?.toHex().orEmpty(),
                selfViewDisclosurePayloadHex = Hex.encode(payload.preparedSelfViewDisclosure.payload),
                userDisclosureBlindingHex = Hex.encode(payload.userDisclosureBlinding),
                fullDisclosureBlindingHex = Hex.encode(payload.fullDisclosureBlinding),
                ownerSignatureHex = Hex.encode(payload.ownerSignature),
                viewTagHexes = payload.viewTags.map(Hex::encode)
            )
        }

        public fun fromJson(json: String): PreparedTransferPayload {
            val obj = JSONObject(json)
            return PreparedTransferPayload(
                version = requiredString(obj, "version"),
                creator = requiredString(obj, "creator"),
                chainId = obj.optString("chain_id", ""),
                expiresAtUnix = obj.optLong("expires_at_unix", 0L),
                rootHex = requiredString(obj, "root_hex"),
                assetIdHex = requiredString(obj, "asset_id_hex"),
                inputs = requiredArray(obj, "inputs").map { entry ->
                    val input = entry as JSONObject
                    PreparedTransferInput(
                        amount = requiredString(input, "amount"),
                        randomnessHex = requiredString(input, "randomness_hex"),
                        spendPubKeyHex = requiredString(input, "spend_pubkey_hex"),
                        viewPubKeyHex = requiredString(input, "view_pubkey_hex"),
                        merklePath = requiredArray(input, "merkle_path").map { it.toString() },
                        merklePathHelper = requiredArray(input, "merkle_path_helper").map { (it as Number).toInt() },
                        noteHashSignatureHex = input.optString("note_hash_signature_hex", ""),
                        nullifierHex = requiredString(input, "nullifier_hex")
                    )
                },
                outputs = requiredArray(obj, "outputs").map { entry ->
                    val output = entry as JSONObject
                    PreparedTransferOutput(
                        amount = requiredString(output, "amount"),
                        randomnessHex = requiredString(output, "randomness_hex"),
                        spendPubKeyHex = requiredString(output, "spend_pubkey_hex"),
                        viewPubKeyHex = requiredString(output, "view_pubkey_hex"),
                        commitmentHex = requiredString(output, "commitment_hex")
                    )
                },
                cipherTextHexes = requiredArray(obj, "cipher_text_hexes").map { it.toString() },
                userPrivacyPolicy = obj.optInt("user_privacy_policy", 0),
                userDisclosureMode = obj.optInt("user_disclosure_mode", 0),
                userDisclosureDigestHex = obj.optString("user_disclosure_digest_hex", ""),
                userDisclosureTargetPubKeyHex = obj.optString("user_disclosure_target_pubkey_hex", ""),
                userDisclosurePayloadHex = obj.optString("user_disclosure_payload_hex", ""),
                auditDisclosureDigestHex = requiredString(obj, "audit_disclosure_digest_hex"),
                auditDisclosureTargetPubKeyHex = requiredString(obj, "audit_disclosure_target_pubkey_hex"),
                auditDisclosurePayloadHex = requiredString(obj, "audit_disclosure_payload_hex"),
                selfViewDisclosureDigestHex = obj.optString("self_view_disclosure_digest_hex", ""),
                selfViewDisclosurePayloadHex = obj.optString("self_view_disclosure_payload_hex", ""),
                userDisclosureBlindingHex = obj.optString("user_disclosure_blinding_hex", ""),
                fullDisclosureBlindingHex = obj.optString("full_disclosure_blinding_hex", ""),
                ownerSignatureHex = obj.optString("owner_signature_hex", ""),
                viewTagHexes = obj.optJSONArray("view_tag_hexes")?.let { array ->
                    List(array.length()) { index -> array.getString(index) }
                } ?: emptyList(),
                payloadHash = requiredString(obj, "payload_hash")
            )
        }

        public fun computePayloadHash(
            version: String,
            creator: String,
            chainId: String,
            expiresAtUnix: Long,
            rootHex: String,
            assetIdHex: String,
            inputs: List<PreparedTransferInput>,
            outputs: List<PreparedTransferOutput>,
            cipherTextHexes: List<String>,
            userPrivacyPolicy: Int,
            userDisclosureMode: Int,
            userDisclosureDigestHex: String,
            userDisclosureTargetPubKeyHex: String,
            userDisclosurePayloadHex: String,
            auditDisclosureDigestHex: String,
            auditDisclosureTargetPubKeyHex: String,
            auditDisclosurePayloadHex: String,
            selfViewDisclosureDigestHex: String,
            selfViewDisclosurePayloadHex: String,
            userDisclosureBlindingHex: String,
            fullDisclosureBlindingHex: String,
            ownerSignatureHex: String,
            viewTagHexes: List<String>
        ): String {
            val lines = mutableListOf<String>()
            fun write(value: Any) {
                lines += value.toString()
            }
            fun writeSlice(values: List<String>) {
                write(values.size)
                values.forEach(::write)
            }
            fun writeIntSlice(values: List<Int>) {
                write(values.size)
                values.forEach(::write)
            }

            write(version)
            write(creator)
            if (isLatestVersion(version)) {
                write(chainId)
                write(expiresAtUnix)
            }
            write(rootHex)
            write(assetIdHex)
            write(userPrivacyPolicy)
            write(userDisclosureMode)
            write(userDisclosureDigestHex)
            write(userDisclosureTargetPubKeyHex)
            write(userDisclosurePayloadHex)
            write(auditDisclosureDigestHex)
            write(auditDisclosureTargetPubKeyHex)
            write(auditDisclosurePayloadHex)
            if (includesSelfView(version)) {
                write(selfViewDisclosureDigestHex)
                write(selfViewDisclosurePayloadHex)
            }
            if (isLatestVersion(version)) {
                write(userDisclosureBlindingHex)
                write(fullDisclosureBlindingHex)
                write(ownerSignatureHex)
            }
            write(inputs.size)
            inputs.forEach { input ->
                write(input.amount)
                write(input.randomnessHex)
                write(input.spendPubKeyHex)
                write(input.viewPubKeyHex)
                writeSlice(input.merklePath)
                writeIntSlice(input.merklePathHelper)
                if (!isLatestVersion(version)) {
                    write(input.noteHashSignatureHex)
                }
                write(input.nullifierHex)
            }
            write(outputs.size)
            outputs.forEach { output ->
                write(output.amount)
                write(output.randomnessHex)
                write(output.spendPubKeyHex)
                write(output.viewPubKeyHex)
                write(output.commitmentHex)
            }
            writeSlice(cipherTextHexes)
            if (includesViewTags(version)) {
                writeSlice(viewTagHexes)
            }

            val source = lines.joinToString(separator = "\n", postfix = "\n")
            return Hex.encode(CryptoPrimitives.sha256(source.encodeToByteArray()))
        }

        private fun requiredString(obj: JSONObject, key: String): String {
            val value = obj.optString(key, "")
            clairveilRequire(value.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
                "Prepared transfer payload missing $key"
            }
            return value
        }

        private fun requiredArray(obj: JSONObject, key: String): List<Any> {
            val array = obj.optJSONArray(key)
            clairveilRequire(array != null, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Prepared transfer payload missing $key"
            }
            val required = array ?: return emptyList()
            return List(required.length()) { index -> required.get(index) }
        }

        private fun requireSupportedVersion(version: String) {
            clairveilRequire(
                version == ClairveilProtocol.TRANSFER_PAYLOAD_VERSION ||
                    version == LEGACY_TRANSFER_PAYLOAD_VERSION_V1 ||
                    version == LEGACY_TRANSFER_PAYLOAD_VERSION_V2 ||
                    version == LEGACY_TRANSFER_PAYLOAD_VERSION_V3 ||
                    version == LEGACY_TRANSFER_PAYLOAD_VERSION_V4,
                ClairveilErrorCode.INVALID_PAYLOAD
            ) {
                "Unsupported prepared transfer payload version $version"
            }
        }

        private fun includesSelfView(version: String): Boolean =
            version != LEGACY_TRANSFER_PAYLOAD_VERSION_V1

        private fun includesViewTags(version: String): Boolean =
            version == ClairveilProtocol.TRANSFER_PAYLOAD_VERSION ||
                version == LEGACY_TRANSFER_PAYLOAD_VERSION_V3 ||
                version == LEGACY_TRANSFER_PAYLOAD_VERSION_V4

        private fun isLatestVersion(version: String): Boolean =
            version == ClairveilProtocol.TRANSFER_PAYLOAD_VERSION
    }
}

private fun requireCanonicalUnsignedDecimal(fieldName: String, value: String) {
    clairveilRequire(value.isNotBlank(), ClairveilErrorCode.INVALID_AMOUNT) {
        "Prepared transfer $fieldName must not be blank"
    }
    val number = try {
        BigInteger(value)
    } catch (error: NumberFormatException) {
        clairveilError(ClairveilErrorCode.INVALID_AMOUNT, "Invalid prepared transfer $fieldName", error)
    }
    clairveilRequire(number >= BigInteger.ZERO, ClairveilErrorCode.INVALID_AMOUNT) {
        "Prepared transfer $fieldName must be non-negative"
    }
    clairveilRequire(number.toString() == value, ClairveilErrorCode.INVALID_AMOUNT) {
        "Prepared transfer $fieldName must be a canonical decimal string"
    }
}

private fun requireCanonicalHex(
    fieldName: String,
    value: String,
    expectedSize: Int? = null,
    allowBlank: Boolean = false
): ByteArray {
    if (allowBlank && value.isEmpty()) {
        return ByteArray(0)
    }
    clairveilRequire(value.isNotBlank(), ClairveilErrorCode.INVALID_HEX) {
        "Prepared transfer $fieldName must not be blank"
    }
    val decoded = Hex.decode(value)
    if (expectedSize != null) {
        clairveilRequire(decoded.size == expectedSize, ClairveilErrorCode.INVALID_HEX) {
            "Prepared transfer $fieldName must be $expectedSize bytes"
        }
    }
    clairveilRequire(value == Hex.encode(decoded), ClairveilErrorCode.INVALID_HEX) {
        "Prepared transfer $fieldName must be lowercase canonical hex without 0x prefix"
    }
    return decoded
}

private fun MerklePath.pathHelpers(): List<Int> =
    pathHelper.takeIf { it.isNotEmpty() }
        ?: List(siblings.size) { depth -> ((leafIndex ushr depth) and 1L).toInt() }
