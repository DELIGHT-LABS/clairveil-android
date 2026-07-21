package io.clairveil.core

import java.math.BigInteger

public class ClairveilCore {
    public fun derivePrivacyMaterial(
        rootSeed: RootSeed,
        addressPrefix: String = "clairs",
        context: String = "clairveil"
    ): PrivacyMaterial {
        val seed = rootSeed.toByteArray()
        clairveilRequire(seed.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_BYTES) {
            "Go-compatible Clairveil root seed must be 32 bytes"
        }
        val spendScalar = GoClairveilCompat.deriveSpendScalar(seed)
        val viewScalar = GoClairveilCompat.deriveViewScalar(seed)
        val disclosureScalar = GoClairveilCompat.deriveDisclosureScalar(seed)
        val spendPublicKey = GoClairveilCompat.derivePublicKey(spendScalar)
        val viewPublicKey = GoClairveilCompat.derivePublicKey(viewScalar)
        val disclosurePublicKey = GoClairveilCompat.derivePublicKey(disclosureScalar)
        val address = ShieldedAddressCodec.encode(
            prefix = addressPrefix,
            spendPublicKey = spendPublicKey,
            viewPublicKey = viewPublicKey,
            depositEncryptionSeed = Bytes32.from(seed)
        )
        return PrivacyMaterial(
            rootSeed = Bytes32.from(seed),
            rootFingerprint = Bytes32.from(CryptoPrimitives.sha256(seed)),
            spendKey = Bytes32.from(GoClairveilCompat.scalarBytes(spendScalar)),
            viewKey = Bytes32.from(GoClairveilCompat.scalarBytes(viewScalar)),
            disclosureKey = Bytes32.from(GoClairveilCompat.scalarBytes(disclosureScalar)),
            disclosurePublicKey = disclosurePublicKey.toPublicKey(GoClairveilCompat.encodePoint(disclosurePublicKey)),
            encryptionPublicKey = address.encryptionPublicKey,
            shieldedAddress = address
        )
    }

    public fun createNote(
        assetId: AssetId,
        amount: BaseUnits,
        recipient: ShieldedAddress,
        memo: String? = null,
        source: NoteSource? = null
    ): ClairveilNote {
        val spendPublicKey = recipient.spendPublicKey
            ?: clairveilError(ClairveilErrorCode.INVALID_ADDRESS, "Shielded address is missing a spend public key")
        val viewPublicKey = recipient.viewPublicKey
            ?: clairveilError(ClairveilErrorCode.INVALID_ADDRESS, "Shielded address is missing a view public key")
        val randomness = GoClairveilCompat.randomFieldElement()
        return ClairveilNote(
            assetId = assetId,
            amount = amount,
            recipient = recipient,
            rho = Bytes32.from(GoClairveilCompat.canonicalBytes(randomness)),
            blinding = Bytes32.from(ByteArray(Bytes32.SIZE)),
            memo = memo,
            source = source,
            receiverSpendPubKeyX = spendPublicKey.x,
            receiverSpendPubKeyY = spendPublicKey.y,
            receiverViewPubKeyX = viewPublicKey.x,
            receiverViewPubKeyY = viewPublicKey.y,
            assetField = GoClairveilCompat.assetIdField(assetId.value),
            randomness = randomness
        )
    }

    public fun noteCommitment(note: ClairveilNote): Bytes32 {
        return Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
                    GoClairveilCompat.domainFieldV1("clairveil.note-commitment.v1"),
                    note.receiverSpendPubKeyX,
                    note.receiverSpendPubKeyY,
                    note.receiverViewPubKeyX,
                    note.receiverViewPubKeyY,
                    note.amount.value,
                    note.assetField,
                    note.randomness
                )
            )
        )
    }

    public fun nullifier(note: ClairveilNote, material: PrivacyMaterial, scope: String = "default"): Bytes32 {
        val commitment = noteCommitment(note)
        return Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
                    GoClairveilCompat.domainFieldV1("clairveil.note-nullifier.v1"),
                    BigInteger(1, commitment.toByteArray()),
                    note.randomness,
                    note.receiverSpendPubKeyX,
                    note.receiverSpendPubKeyY
                )
            )
        )
    }

    public fun encryptNote(note: ClairveilNote): EncryptedNote {
        val nonce = CryptoPrimitives.randomBytes(EncryptedNote.NONCE_SIZE)
        val seed = note.recipient.depositEncryptionSeed
            ?: clairveilError(ClairveilErrorCode.INVALID_NOTE, "Deposit note encryption requires the owner's root seed")
        val key = CryptoPrimitives.sha256(seed.toByteArray())
        val ciphertext = CryptoPrimitives.aesGcmEncrypt(
            key = key,
            nonce = nonce,
            plaintext = ClairveilNoteCodec.encode(note),
            aad = ByteArray(0)
        )
        return EncryptedNote(
            version = ClairveilProtocol.NOTE_VERSION,
            recipientKey = note.recipient.encryptionPublicKey,
            keySalt = note.rho,
            nonce = nonce,
            ciphertext = ciphertext
        )
    }

    public fun decryptNote(encryptedNote: EncryptedNote, material: PrivacyMaterial): ClairveilNote? {
        if (encryptedNote.ephemeralPublicKey != null) {
            return decryptTransferNote(encryptedNote, material)
        }
        val key = CryptoPrimitives.sha256(material.rootSeed.toByteArray())
        return try {
            val plaintext = CryptoPrimitives.aesGcmDecrypt(key, encryptedNote.nonce, encryptedNote.ciphertext, ByteArray(0))
            decodeOwnedNote(plaintext, material)
        } catch (_: ClairveilException) {
            null
        }
    }

    public fun decodeUserDisclosure(
        policy: Int,
        mode: Int,
        preparedDisclosure: PreparedDisclosure,
        disclosureKey: Bytes32? = null
    ): DecodedUserDisclosure {
        val disclosurePolicy = TransferDisclosurePolicy.fromWireValue(policy)
        val disclosureMode = UserDisclosureMode.fromWireValue(mode)
        if (disclosurePolicy == TransferDisclosurePolicy.ALL_PRIVATE || disclosureMode == UserDisclosureMode.NONE) {
            clairveilRequire(disclosurePolicy == TransferDisclosurePolicy.ALL_PRIVATE, ClairveilErrorCode.INVALID_PAYLOAD) {
                "User disclosure mode NONE is only valid for all-private transfers"
            }
            return DecodedUserDisclosure(
                policy = disclosurePolicy,
                mode = disclosureMode,
                digest = preparedDisclosure.digest,
                targetPubKey = preparedDisclosure.targetPubKey.copyOf(),
                payload = preparedDisclosure.payload.copyOf(),
                plaintext = null
            )
        }

        val plaintext = when (disclosureMode) {
            UserDisclosureMode.PUBLIC -> preparedDisclosure.payload
            UserDisclosureMode.RECIPIENT_ENCRYPTED -> {
                val key = disclosureKey
                    ?: throw ClairveilException(
                        ClairveilErrorCode.INVALID_PAYLOAD,
                        "Recipient-encrypted user disclosure requires a disclosure private key"
                    )
                val rawCipherText = unwrapDisclosureCipherText(preparedDisclosure.payload, DisclosurePlane.USER)
                GoClairveilCompat.asymDecrypt(
                    ciphertext = rawCipherText,
                    privateScalar = BigInteger(1, key.toByteArray())
                )
            }
            UserDisclosureMode.NONE -> null
        }

        return DecodedUserDisclosure(
            policy = disclosurePolicy,
            mode = disclosureMode,
            digest = preparedDisclosure.digest,
            targetPubKey = preparedDisclosure.targetPubKey.copyOf(),
            payload = preparedDisclosure.payload.copyOf(),
            plaintext = plaintext?.copyOf()
        )
    }

    public fun decodeDisclosurePayloadJson(payloadJson: ByteArray): DisclosureV4Payload =
        decodeDisclosurePayload(payloadJson, preferredFullPlane = DisclosurePlane.AUDIT)

    private fun decodeDisclosurePayload(payloadJson: ByteArray, preferredFullPlane: DisclosurePlane): DisclosureV4Payload {
        if (FixedPayloadV1.isDisclosurePlaintextV1(payloadJson)) {
            return decodeFixedDisclosurePayload(payloadJson, preferredFullPlane)
        }
        val json = try {
            org.json.JSONObject(payloadJson.decodeToString())
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Failed to decode disclosure payload JSON", error)
        }
        val plane = DisclosurePlane.fromWireValue(json.optString("plane").ifBlank { DisclosurePlane.USER.wireValue })
        return DisclosureV4Payload(
            version = json.optString("version").ifBlank { ClairveilProtocol.DISCLOSURE_PAYLOAD_VERSION },
            plane = plane,
            policy = json.optInt("policy", 0),
            outputIndex = json.optInt("output_index", -1),
            commitment = decodeCanonicalBytes32(json.optString("commitment_hex"), "disclosure commitment"),
            disclosureDigest = json.optString("disclosure_digest_hex")
                .takeIf { it.isNotBlank() }
                ?.let { decodeCanonicalBytes32(it, "disclosure digest") },
            amount = json.optString("amount")
                .takeIf { it.isNotBlank() }
                ?.let { parseCanonicalDisclosureAmount(it) },
            assetId = json.optString("asset_id_hex")
                .takeIf { it.isNotBlank() }
                ?.let { decodeCanonicalBytes32(it, "disclosure asset id") },
            assetDenom = json.optString("asset_denom").takeIf { it.isNotBlank() },
            fromShieldedAddress = json.optString("from_shielded_address").takeIf { it.isNotBlank() },
            toShieldedAddress = json.optString("to_shielded_address").takeIf { it.isNotBlank() },
            disclosureBlinding = json.optString("blinding_hex")
                .takeIf { it.isNotBlank() }
                ?.let { decodeCanonicalBytes32(it, "disclosure blinding") }
        )
    }

    public fun decodeDisclosurePayloadHex(payloadHex: String): DisclosureV4Payload =
        decodeDisclosurePayloadJson(decodeCanonicalHex(payloadHex, "disclosure payload"))

    public fun decryptDisclosurePayload(cipherText: ByteArray, disclosureKey: Bytes32): DisclosureV4Payload {
        val rawCipherText = unwrapDisclosureCipherText(cipherText)
        val plaintext = try {
            GoClairveilCompat.asymDecrypt(
                ciphertext = rawCipherText,
                privateScalar = BigInteger(1, disclosureKey.toByteArray())
            )
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Failed to decrypt disclosure payload", error)
        }
        return decodeDisclosurePayload(plaintext, preferredFullPlane = DisclosurePlane.AUDIT)
    }

    public fun decryptDisclosurePayloadHex(cipherTextHex: String, disclosureKey: Bytes32): DisclosureV4Payload =
        decryptDisclosurePayload(decodeCanonicalHex(cipherTextHex, "disclosure ciphertext"), disclosureKey)

    public fun verifyDisclosurePayload(
        payload: DisclosureV4Payload,
        onChainDisclosureDigest: Bytes32? = null
    ): DisclosureVerificationReport =
        verifyDisclosurePayloadWith(
            payload = payload,
            onChainDisclosureDigest = onChainDisclosureDigest,
            computeExpected = ::computeExpectedDisclosureDigest
        )

    public fun verifyBatchDisclosurePayload(
        payload: DisclosureV4Payload,
        onChainDisclosureDigest: Bytes32? = null
    ): DisclosureVerificationReport =
        verifyDisclosurePayloadWith(
            payload = payload,
            onChainDisclosureDigest = onChainDisclosureDigest,
            computeExpected = ::computeExpectedBatchDisclosureDigest
        )

    private fun verifyDisclosurePayloadWith(
        payload: DisclosureV4Payload,
        onChainDisclosureDigest: Bytes32?,
        computeExpected: (DisclosureV4Payload) -> Pair<Bytes32, Boolean>
    ): DisclosureVerificationReport {
        val localDigest = payload.disclosureDigest ?: clairveilError(
            ClairveilErrorCode.INVALID_DISCLOSURE,
            "Disclosure payload is missing disclosure_digest_hex"
        )
        val computed = runCatching { computeExpected(payload) }.getOrNull()
        if (computed == null && onChainDisclosureDigest != null && localDigest == onChainDisclosureDigest) {
            return DisclosureVerificationReport(
                verified = true,
                localDisclosureDigestMatch = true,
                assetDenomVerified = payload.assetDenom?.let {
                    payload.assetId?.let { asset -> BigInteger(1, asset.toByteArray()) == GoClairveilCompat.assetIdField(it) }
                } ?: false,
                onChainDisclosureDigestUsed = true,
                onChainDisclosureDigestMatch = true
            )
        }
        val (expectedDigest, assetDenomVerified) = computed ?: clairveilError(
            ClairveilErrorCode.INVALID_DISCLOSURE,
            "Disclosure payload does not contain enough data to verify its digest"
        )
        val localDigestMatch = localDigest == expectedDigest
        if (!localDigestMatch && !(payload.disclosureBlinding == null && onChainDisclosureDigest != null && localDigest == onChainDisclosureDigest)) {
            throw ClairveilException(
                ClairveilErrorCode.DISCLOSURE_DIGEST_MISMATCH,
                "Disclosure digest mismatch: payload has ${localDigest.toHex()}, expected ${expectedDigest.toHex()}"
            )
        }
        val effectiveLocalDigestMatch = localDigestMatch ||
            (payload.disclosureBlinding == null && onChainDisclosureDigest != null && localDigest == onChainDisclosureDigest)

        val onChainDigestUsed = onChainDisclosureDigest != null
        val onChainDigestMatch = onChainDisclosureDigest?.let { it == expectedDigest || it == localDigest }
        if (onChainDigestUsed && onChainDigestMatch != true) {
            throw ClairveilException(
                ClairveilErrorCode.DISCLOSURE_DIGEST_MISMATCH,
                "On-chain disclosure digest mismatch: event has ${onChainDisclosureDigest!!.toHex()}, decoded payload resolves to ${expectedDigest.toHex()}"
            )
        }

        return DisclosureVerificationReport(
            verified = effectiveLocalDigestMatch && (!onChainDigestUsed || onChainDigestMatch == true),
            localDisclosureDigestMatch = effectiveLocalDigestMatch,
            assetDenomVerified = assetDenomVerified,
            onChainDisclosureDigestUsed = onChainDigestUsed,
            onChainDisclosureDigestMatch = onChainDigestMatch
        )
    }

    public fun decodePublicUserDisclosure(
        preparedDisclosure: PreparedDisclosure,
        onChainDisclosureDigest: Bytes32? = preparedDisclosure.digest
    ): DecodedDisclosureV4 = decodePublicDisclosure(
        preparedDisclosure = preparedDisclosure,
        expectedPlane = DisclosurePlane.USER,
        onChainDisclosureDigest = onChainDisclosureDigest
    )

    public fun decodeRecipientEncryptedUserDisclosure(
        preparedDisclosure: PreparedDisclosure,
        disclosureKey: Bytes32,
        onChainDisclosureDigest: Bytes32? = preparedDisclosure.digest
    ): DecodedDisclosureV4 = decryptDisclosure(
        preparedDisclosure = preparedDisclosure,
        disclosureKey = disclosureKey,
        expectedPlane = DisclosurePlane.USER,
        onChainDisclosureDigest = onChainDisclosureDigest
    )

    public fun decodeAuditDisclosure(
        preparedDisclosure: PreparedDisclosure,
        disclosureKey: Bytes32,
        onChainDisclosureDigest: Bytes32? = preparedDisclosure.digest
    ): DecodedDisclosureV4 = decryptDisclosure(
        preparedDisclosure = preparedDisclosure,
        disclosureKey = disclosureKey,
        expectedPlane = DisclosurePlane.AUDIT,
        onChainDisclosureDigest = onChainDisclosureDigest
    )

    public fun decodeSelfViewDisclosure(
        preparedDisclosure: PreparedDisclosure,
        disclosureKey: Bytes32,
        onChainDisclosureDigest: Bytes32? = preparedDisclosure.digest
    ): DecodedDisclosureV4 = decryptDisclosure(
        preparedDisclosure = preparedDisclosure,
        disclosureKey = disclosureKey,
        expectedPlane = DisclosurePlane.SELF_VIEW,
        onChainDisclosureDigest = onChainDisclosureDigest
    )

    public fun decodeTransferDisclosure(
        event: NormalizedPrivacyEvent.ShieldedTransfer,
        plane: DisclosurePlane,
        disclosureKey: Bytes32? = null
    ): DecodedDisclosureV4 = when (plane) {
        DisclosurePlane.USER -> {
            when (UserDisclosureMode.fromWireValue(event.userDisclosureMode)) {
                UserDisclosureMode.PUBLIC -> decodePublicUserDisclosure(
                    preparedDisclosure = event.preparedUserDisclosure,
                    onChainDisclosureDigest = event.preparedUserDisclosure.digest
                )
                UserDisclosureMode.RECIPIENT_ENCRYPTED -> decodeRecipientEncryptedUserDisclosure(
                    preparedDisclosure = event.preparedUserDisclosure,
                    disclosureKey = disclosureKey ?: clairveilError(
                        ClairveilErrorCode.INVALID_DISCLOSURE,
                        "Recipient-encrypted user disclosure requires a disclosure private key"
                    ),
                    onChainDisclosureDigest = event.preparedUserDisclosure.digest
                )
                UserDisclosureMode.NONE -> clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Transfer event does not contain a decodable user disclosure payload"
                )
            }
        }
        DisclosurePlane.AUDIT -> decodeAuditDisclosure(
            preparedDisclosure = event.preparedAuditDisclosure,
            disclosureKey = disclosureKey ?: clairveilError(
                ClairveilErrorCode.INVALID_DISCLOSURE,
                "Audit disclosure requires a disclosure private key"
            ),
            onChainDisclosureDigest = event.preparedAuditDisclosure.digest
        )
        DisclosurePlane.SELF_VIEW -> decodeSelfViewDisclosure(
            preparedDisclosure = event.preparedSelfViewDisclosure,
            disclosureKey = disclosureKey ?: clairveilError(
                ClairveilErrorCode.INVALID_DISCLOSURE,
                "Self-view disclosure requires a disclosure private key"
            ),
            onChainDisclosureDigest = event.preparedSelfViewDisclosure.digest
        )
    }

    public fun decodeBatchUserDisclosure(
        outputIndex: Int,
        output: BatchTransferMessageOutput,
        disclosureKey: Bytes32? = null
    ): DecodedDisclosureV4 {
        val mode = UserDisclosureMode.fromWireValue(output.userDisclosureMode)
        val digest = output.userDisclosureDigest.takeIf { it.isNotEmpty() }?.let(Bytes32::from)
        val plaintext = when (mode) {
            UserDisclosureMode.PUBLIC -> output.userDisclosurePayload
            UserDisclosureMode.RECIPIENT_ENCRYPTED -> {
                val key = disclosureKey ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Recipient-encrypted batch user disclosure requires a disclosure private key"
                )
                val rawCipherText = unwrapDisclosureCipherText(output.userDisclosurePayload, DisclosurePlane.USER)
                GoClairveilCompat.asymDecrypt(
                    ciphertext = rawCipherText,
                    privateScalar = BigInteger(1, key.toByteArray())
                )
            }
            UserDisclosureMode.NONE -> clairveilError(
                ClairveilErrorCode.INVALID_DISCLOSURE,
                "Batch output does not contain a decodable user disclosure payload"
            )
        }
        return decodeBatchDisclosurePlaintext(
            plaintext = plaintext,
            expectedPlane = DisclosurePlane.USER,
            expectedOutputIndex = outputIndex,
            onChainDisclosureDigest = digest
        )
    }

    public fun decodeBatchAuditDisclosure(
        outputIndex: Int,
        output: BatchTransferMessageOutput,
        disclosureKey: Bytes32,
        onChainDisclosureDigest: Bytes32? = Bytes32.from(output.fullDisclosureDigest)
    ): DecodedDisclosureV4 =
        decodeEncryptedBatchFullDisclosure(
            outputIndex = outputIndex,
            payload = output.auditDisclosurePayload,
            disclosureKey = disclosureKey,
            expectedPlane = DisclosurePlane.AUDIT,
            onChainDisclosureDigest = onChainDisclosureDigest
        )

    public fun decodeBatchSelfViewDisclosure(
        outputIndex: Int,
        output: BatchTransferMessageOutput,
        disclosureKey: Bytes32,
        onChainDisclosureDigest: Bytes32? = Bytes32.from(output.fullDisclosureDigest)
    ): DecodedDisclosureV4 =
        decodeEncryptedBatchFullDisclosure(
            outputIndex = outputIndex,
            payload = output.selfViewDisclosurePayload,
            disclosureKey = disclosureKey,
            expectedPlane = DisclosurePlane.SELF_VIEW,
            onChainDisclosureDigest = onChainDisclosureDigest
        )

    public fun buildTransferPayload(
        inputs: List<SpendableNote>,
        outputNotes: List<ClairveilNote>,
        material: PrivacyMaterial,
        root: Bytes32,
        creator: String = "",
        chainId: String = "clairveil-local-1",
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        assetDenom: String = outputNotes.firstOrNull()?.assetId?.value ?: inputs.firstOrNull()?.note?.assetId?.value ?: "",
        auditDisclosureTargetPubKey: ByteArray = ByteArray(0),
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(),
        includeUserDisclosure: Boolean = true,
        includeAuditDisclosure: Boolean = true,
        includeSelfViewDisclosure: Boolean = true
    ): TransferPayload {
        clairveilRequire(assetDenom.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload requires an asset denom"
        }
        clairveilRequire(inputs.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload requires exactly two inputs for the current Clairveil circuit"
        }
        clairveilRequire(outputNotes.size in 1..2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload requires one recipient output plus optional change"
        }
        clairveilRequire(auditDisclosureTargetPubKey.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload requires the chain audit disclosure target public key"
        }
        val totalInput = inputs.fold(BaseUnits.ZERO) { acc, spendable -> acc + spendable.note.amount }
        val totalOutput = outputNotes.fold(BaseUnits.ZERO) { acc, note -> acc + note.amount }
        clairveilRequire(totalInput >= totalOutput, ClairveilErrorCode.INVALID_AMOUNT) {
            "Transfer outputs exceed selected inputs"
        }
        val preparedOutputNotes = if (outputNotes.size == 1) {
            outputNotes + createNote(
                assetId = outputNotes.first().assetId,
                amount = totalInput - totalOutput,
                recipient = material.shieldedAddress,
                memo = "Change"
            )
        } else {
            outputNotes
        }
        clairveilRequire(preparedOutputNotes.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer payload requires exactly two outputs for the current Clairveil circuit"
        }
        val spendScalar = BigInteger(1, material.spendKey.toByteArray())
        val spendPublicKey = material.spendPublicKey
            ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Privacy material is missing its spend public key")
        val transferInputs = inputs.map { spendable ->
            TransferInput(
                assetId = spendable.note.assetId,
                amount = spendable.note.amount,
                commitment = spendable.commitment,
                nullifier = spendable.nullifier ?: nullifier(spendable.note, material),
                merklePath = spendable.merklePath,
                note = spendable.note
            )
        }
        val outputs = preparedOutputNotes.mapIndexed { index, note ->
            val commitment = noteCommitment(note)
            val encrypted = encryptTransferNoteWithViewTag(
                note = note,
                outputCommitment = commitment,
                outputIndex = index
            )
            TransferOutput(
                note = note,
                commitment = commitment,
                encryptedNote = encrypted.encryptedNote,
                viewTag = encrypted.viewTag
            )
        }
        val firstOutput = preparedOutputNotes.first()
        val userDisclosureBlinding = if (userDisclosureOptions.policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            BigInteger.ZERO
        } else {
            randomDisclosureBlinding(preparedOutputNotes.first().randomness)
        }
        val fullDisclosureBlinding = randomDisclosureBlinding(
            preparedOutputNotes.first().randomness,
            forbidden = listOf(userDisclosureBlinding)
        )
        val disclosure = DisclosurePayload(
            version = "v1",
            assetId = firstOutput.assetId,
            amount = totalOutput,
            recipient = preparedOutputNotes.joinToString(separator = ",") { it.recipient.encoded },
            memo = firstOutput.memo,
            digest = PayloadHasher.disclosureDigest(
                assetId = firstOutput.assetId,
                amount = totalOutput,
                recipient = preparedOutputNotes.joinToString(separator = ",") { it.recipient.encoded },
                memo = firstOutput.memo
            )
        )
        val auditDisclosure = buildAuditDisclosure(
            fromNote = inputs.first().note,
            recipientOutput = outputs.first(),
            assetDenom = assetDenom,
            targetPubKey = auditDisclosureTargetPubKey,
            fullDisclosureBlinding = fullDisclosureBlinding
        )
        val userDisclosure = buildUserDisclosure(
            fromNote = inputs.first().note,
            recipientOutput = outputs.first(),
            assetDenom = assetDenom,
            options = userDisclosureOptions,
            userDisclosureBlinding = userDisclosureBlinding
        )
        val selfViewDisclosure = buildSelfViewDisclosure(
            fromNote = inputs.first().note,
            recipientOutput = outputs.first(),
            assetDenom = assetDenom,
            targetPubKey = material.disclosurePublicKey?.compressed?.toByteArray()
                ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Privacy material is missing its disclosure public key"),
            fullDisclosureBlinding = fullDisclosureBlinding
        )
        val effectiveUserDisclosure = userDisclosure
        val effectiveAuditDisclosure = auditDisclosure.takeIf { includeAuditDisclosure }
            ?: PreparedDisclosure(digest = Bytes32.from(ByteArray(Bytes32.SIZE)))
        val effectiveSelfViewDisclosure = selfViewDisclosure.takeIf { includeSelfViewDisclosure }
            ?: PreparedDisclosure(digest = null)
        val payloadDigest = ClairveilIntentV1.transferPayloadDigest(
            root = root,
            nullifiers = transferInputs.map { it.nullifier },
            commitments = outputs.map { it.commitment },
            cipherTexts = outputs.map { it.encryptedNote.toByteArray() },
            viewTags = outputs.map { it.viewTag },
            userPrivacyPolicy = userDisclosureOptions.policy.wireValue,
            userDisclosureMode = userDisclosureOptions.mode.wireValue,
            preparedUserDisclosure = effectiveUserDisclosure,
            preparedAuditDisclosure = effectiveAuditDisclosure,
            preparedSelfViewDisclosure = effectiveSelfViewDisclosure,
            expiresAtUnix = expiresAtUnix
        )
        val ownerIntent = ClairveilIntentV1.transferIntent(
            chainId = chainId,
            merkleRoot = root,
            assetId = inputs.first().note.assetField,
            nullifiers = transferInputs.map { it.nullifier },
            commitments = outputs.map { it.commitment },
            userDisclosureDigest = effectiveUserDisclosure.digest,
            fullDisclosureDigest = effectiveAuditDisclosure.digest
                ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Transfer payload missing full disclosure digest"),
            payloadDigest = payloadDigest,
            expiresAtUnix = expiresAtUnix
        )
        val ownerSignature = GoClairveilCompat.signNoteHash(
            messageHash = ownerIntent,
            spendScalar = spendScalar,
            spendPublicKey = EdwardsPoint(spendPublicKey.x, spendPublicKey.y)
        )
        return TransferPayload(
            creator = creator,
            chainId = chainId,
            expiresAtUnix = expiresAtUnix,
            root = root,
            assetId = firstOutput.assetId,
            inputs = transferInputs,
            outputs = outputs,
            userDisclosure = disclosure.takeIf {
                includeUserDisclosure && userDisclosureOptions.policy != TransferDisclosurePolicy.ALL_PRIVATE
            },
            auditDisclosure = disclosure.takeIf { includeAuditDisclosure },
            userPrivacyPolicy = userDisclosureOptions.policy.wireValue,
            userDisclosureMode = userDisclosureOptions.mode.wireValue,
            preparedUserDisclosure = effectiveUserDisclosure,
            preparedAuditDisclosure = effectiveAuditDisclosure,
            preparedSelfViewDisclosure = effectiveSelfViewDisclosure,
            userDisclosureBlinding = GoClairveilCompat.canonicalBytes(userDisclosureBlinding)
                .takeUnless { userDisclosureBlinding == BigInteger.ZERO } ?: ByteArray(0),
            fullDisclosureBlinding = GoClairveilCompat.canonicalBytes(fullDisclosureBlinding),
            ownerSignature = ownerSignature
        )
    }

    public fun buildWithdrawPayload(
        input: SpendableNote,
        material: PrivacyMaterial,
        root: Bytes32,
        transparentRecipient: String,
        chainId: String = "clairveil-local-1",
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        includeDisclosure: Boolean = true
    ): WithdrawPayload {
        val recipientBytes = Bech32.decode(transparentRecipient).second
        val spendScalar = BigInteger(1, material.spendKey.toByteArray())
        val spendPublicKey = material.spendPublicKey
            ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Privacy material is missing its spend public key")
        val nullifier = input.nullifier ?: nullifier(input.note, material)
        val spendIntent = ClairveilIntentV1.spendIntent(
            chainId = chainId,
            merkleRoot = root,
            nullifier = nullifier,
            amount = input.note.amount.value,
            assetId = input.note.assetField,
            recipientBytes = recipientBytes,
            expiresAtUnix = expiresAtUnix
        )
        val transferInput = TransferInput(
            assetId = input.note.assetId,
            amount = input.note.amount,
            commitment = input.commitment,
            nullifier = nullifier,
            merklePath = input.merklePath,
            note = input.note,
            noteHashSignature = GoClairveilCompat.signNoteHash(
                messageHash = spendIntent,
                spendScalar = spendScalar,
                spendPublicKey = EdwardsPoint(spendPublicKey.x, spendPublicKey.y)
            )
        )
        val disclosure = DisclosurePayload(
            version = "v1",
            assetId = input.note.assetId,
            amount = input.note.amount,
            recipient = transparentRecipient,
            memo = input.note.memo,
            digest = PayloadHasher.disclosureDigest(
                assetId = input.note.assetId,
                amount = input.note.amount,
                recipient = transparentRecipient,
                memo = input.note.memo
            )
        )
        return WithdrawPayload(
            root = root,
            input = transferInput,
            transparentRecipient = transparentRecipient,
            disclosure = disclosure.takeIf { includeDisclosure },
            assetDenom = input.note.assetId.value,
            chainId = chainId,
            expiresAtUnix = expiresAtUnix,
            recipientBytes = recipientBytes,
            spendNoteHashSignature = transferInput.noteHashSignature,
            newNoteCommitment = ByteArray(Bytes32.SIZE),
            encryptedNote = ByteArray(Bytes32.SIZE)
        )
    }

    public fun planBatchTransfer(
        spendableNotes: List<SpendableNote>,
        payments: List<BatchTransferPayment>,
        material: PrivacyMaterial,
        outputMode: BatchTransferOutputMode = BatchTransferOutputMode.COMPACT,
        paddingCount: Int = 0
    ): BatchTransferPlan =
        ClairveilBatchPlanner.planBatchTransfer(
            spendableNotes = spendableNotes,
            payments = payments,
            changeAddress = material.shieldedAddress,
            outputMode = outputMode,
            paddingCount = paddingCount
        )

    public fun buildBatchTransferPayload(
        plan: BatchTransferPlan,
        material: PrivacyMaterial,
        creator: String = "",
        chainId: String,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        auditKeyId: String,
        auditKeyEpoch: Long,
        auditDisclosureTargetPubKey: ByteArray,
        selfViewDisclosureTargetPubKey: ByteArray = material.disclosurePublicKey?.compressed?.toByteArray()
            ?: ByteArray(0),
        disableSelfViewDisclosure: Boolean = false
    ): PreparedBatchTransferPayload {
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer chain id is required"
        }
        clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer expires_at_unix must be positive"
        }
        val ownerSpend = material.spendPublicKey
            ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Privacy material is missing its spend public key")
        val ownerView = material.viewPublicKey
            ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Privacy material is missing its view public key")
        val spendScalar = BigInteger(1, material.spendKey.toByteArray())
        val auditTarget = GoClairveilCompat.decodePoint(auditDisclosureTargetPubKey)
        val selfViewTarget = if (disableSelfViewDisclosure) {
            null
        } else {
            GoClairveilCompat.decodePoint(selfViewDisclosureTargetPubKey)
        }

        validateBatchPlanOwnership(
            plan = plan,
            ownerSpend = EdwardsPoint(ownerSpend.x, ownerSpend.y),
            ownerView = EdwardsPoint(ownerView.x, ownerView.y)
        )
        val root = plan.inputs.first().merklePath.root
        clairveilRequire(plan.inputs.all { it.merklePath.root == root }, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer inputs must share one merkle root"
        }
        val assetField = plan.inputs.first().note.assetField
        clairveilRequire(plan.inputs.all { it.note.assetField == assetField }, ClairveilErrorCode.INVALID_AMOUNT) {
            "Batch transfer inputs must share one asset field"
        }

        val preparedInputs = plan.inputs.map { input ->
            val helpers = input.merklePath.batchHelpers()
            clairveilRequire(input.merklePath.siblings.size == 32 && helpers.size == 32, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Batch transfer merkle paths must be 32 levels"
            }
            PreparedBatchTransferInput(
                note = input.note,
                merklePath = input.merklePath.siblings.map { it.toHex() },
                merklePathHelper = helpers,
                nullifier = input.nullifier ?: nullifier(input.note, material)
            )
        }

        val usedSecrets = mutableSetOf<BigInteger>()
        plan.inputs.forEach { usedSecrets += it.note.randomness }
        val preparedOutputs = plan.outputs.map { output ->
            val note = createNote(
                assetId = output.assetId,
                amount = output.amount,
                recipient = output.recipient,
                memo = output.kind.wireValue
            )
            usedSecrets += note.randomness
            val userBlinding = if (output.disclosureOptions.policy == TransferDisclosurePolicy.ALL_PRIVATE) {
                BigInteger.ZERO
            } else {
                freshBatchSecret(usedSecrets)
            }
            val fullBlinding = freshBatchSecret(usedSecrets)
            PreparedBatchTransferOutput(
                kind = output.kind,
                note = note,
                privacyPolicy = output.disclosureOptions.policy.wireValue,
                disclosureMode = output.disclosureOptions.mode.wireValue,
                disclosureTargetPubKey = output.disclosureOptions.targetPubKey.copyOf(),
                userDisclosureBlinding = userBlinding,
                fullDisclosureBlinding = fullBlinding
            )
        }

        val messageOutputs = mutableListOf<BatchTransferMessageOutput>()
        val commitmentValues = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS) { BigInteger.ZERO }
        val userDigestValues = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS) { BigInteger.ZERO }
        val fullDigestValues = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS) { BigInteger.ZERO }
        val policies = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS) { 0 }
        val ownerNote = preparedInputs.first().note

        preparedOutputs.forEachIndexed { index, output ->
            val note = output.note
            val commitment = noteCommitment(note)
            commitmentValues[index] = BigInteger(1, commitment.toByteArray())
            policies[index] = output.privacyPolicy
            val encrypted = encryptTransferNoteWithViewTag(
                note = note,
                outputCommitment = commitment,
                outputIndex = index
            )
            val transferEnvelope = FixedPayloadV1.wrapEncryptedEnvelope(
                kind = EncryptedEnvelopeKindV1.TRANSFER_NOTE,
                cipherText = ClairveilNoteCodec.encodeRawEncrypted(encrypted.encryptedNote)
            )
            val userDisclosure = buildBatchUserDisclosure(
                outputIndex = index,
                ownerNote = ownerNote,
                output = output,
                commitment = commitment
            )
            val fullDisclosure = buildBatchFullDisclosure(
                outputIndex = index,
                ownerNote = ownerNote,
                output = output,
                commitment = commitment
            )
            userDigestValues[index] = userDisclosure.digestField
            fullDigestValues[index] = fullDisclosure.digestField

            val auditPayload = FixedPayloadV1.wrapEncryptedEnvelope(
                kind = EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE,
                cipherText = GoClairveilCompat.asymEncrypt(fullDisclosure.plaintext, auditTarget)
            )
            val selfPayload = selfViewTarget?.let { target ->
                FixedPayloadV1.wrapEncryptedEnvelope(
                    kind = EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE,
                    cipherText = GoClairveilCompat.asymEncrypt(fullDisclosure.plaintext, target)
                )
            } ?: ByteArray(0)

            messageOutputs += BatchTransferMessageOutput(
                commitment = commitment,
                cipherText = transferEnvelope,
                viewTag = encrypted.viewTag,
                userPrivacyPolicy = output.privacyPolicy,
                userDisclosureMode = output.disclosureMode,
                userDisclosureDigest = userDisclosure.digestBytes,
                userDisclosureTargetPubKey = userDisclosure.targetPubKey,
                userDisclosurePayload = userDisclosure.payload,
                fullDisclosureDigest = fullDisclosure.digestBytes,
                auditDisclosurePayload = auditPayload,
                selfViewDisclosurePayload = selfPayload
            )
        }

        val nullifierValues = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS) { BigInteger.ZERO }
        preparedInputs.forEachIndexed { index, input ->
            nullifierValues[index] = BigInteger(1, input.nullifier.toByteArray())
        }
        val nullifierRoot = BatchTransferContractsV1.vectorRoot(
            kind = BatchVectorKindV1.NULLIFIER,
            count = preparedInputs.size,
            values = nullifierValues
        )
        val commitmentRoot = BatchTransferContractsV1.vectorRoot(
            kind = BatchVectorKindV1.COMMITMENT,
            count = preparedOutputs.size,
            values = commitmentValues
        )
        val userDisclosureRoot = BatchTransferContractsV1.userDisclosureVectorRoot(
            count = preparedOutputs.size,
            policies = policies,
            rawDigests = userDigestValues
        )
        val fullDisclosureRoot = BatchTransferContractsV1.vectorRoot(
            kind = BatchVectorKindV1.FULL_DISCLOSURE,
            count = preparedOutputs.size,
            values = fullDigestValues
        )
        val effect = BatchTransferEffectV1(
            root = root,
            nullifiers = preparedInputs.map { it.nullifier },
            outputs = messageOutputs,
            auditKeyId = auditKeyId,
            auditKeyEpoch = auditKeyEpoch,
            auditDisclosureTargetPubKey = auditDisclosureTargetPubKey,
            expiresAtUnix = expiresAtUnix
        )
        val payloadDigest = BatchTransferContractsV1.payloadDigest(effect)
        val expectedIntent = BatchTransferContractsV1.batchTransferIntent(
            chainId = chainId,
            root = root,
            inputCount = preparedInputs.size,
            outputCount = preparedOutputs.size,
            assetId = assetField,
            nullifierRoot = nullifierRoot,
            commitmentRoot = commitmentRoot,
            userDisclosureRoot = userDisclosureRoot,
            fullDisclosureRoot = fullDisclosureRoot,
            payloadDigest = payloadDigest,
            expiresAtUnix = expiresAtUnix
        )
        val ownerSignature = GoClairveilCompat.signNoteHash(
            messageHash = expectedIntent,
            spendScalar = spendScalar,
            spendPublicKey = EdwardsPoint(ownerSpend.x, ownerSpend.y)
        )

        return PreparedBatchTransferPayload(
            creator = creator,
            chainId = chainId,
            expiresAtUnix = expiresAtUnix,
            root = root,
            assetId = assetField,
            inputs = preparedInputs,
            outputs = preparedOutputs,
            messageOutputs = messageOutputs,
            auditKeyId = auditKeyId,
            auditKeyEpoch = auditKeyEpoch,
            auditDisclosureTargetPubKey = auditDisclosureTargetPubKey,
            nullifierRoot = nullifierRoot,
            commitmentRoot = commitmentRoot,
            userDisclosureRoot = userDisclosureRoot,
            fullDisclosureRoot = fullDisclosureRoot,
            payloadDigestHi = payloadDigest.hi,
            payloadDigestLo = payloadDigest.lo,
            expectedIntent = expectedIntent,
            ownerSignature = ownerSignature
        )
    }

    private data class BatchDisclosureArtifacts(
        val digestField: BigInteger,
        val digestBytes: ByteArray,
        val targetPubKey: ByteArray = ByteArray(0),
        val payload: ByteArray = ByteArray(0),
        val plaintext: ByteArray = ByteArray(0)
    )

    private fun validateBatchPlanOwnership(
        plan: BatchTransferPlan,
        ownerSpend: EdwardsPoint,
        ownerView: EdwardsPoint
    ) {
        clairveilRequire(plan.inputs.size in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer input count must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS}"
        }
        clairveilRequire(plan.outputs.size in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output count must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS}"
        }
        clairveilRequire(
            plan.inputs.all { input ->
                input.note.receiverSpendPubKeyX == ownerSpend.x &&
                    input.note.receiverSpendPubKeyY == ownerSpend.y &&
                    input.note.receiverViewPubKeyX == ownerView.x &&
                    input.note.receiverViewPubKeyY == ownerView.y
            },
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Batch transfer inputs must belong to the common owner"
        }
        val inputTotal = plan.inputs.fold(BaseUnits.ZERO) { acc, input -> acc + input.note.amount }
        val outputTotal = plan.outputs.fold(BaseUnits.ZERO) { acc, output -> acc + output.amount }
        clairveilRequire(inputTotal == outputTotal, ClairveilErrorCode.INVALID_AMOUNT) {
            "Batch transfer input/output conservation mismatch"
        }
        val assetId = plan.inputs.first().note.assetId
        clairveilRequire(plan.outputs.all { it.assetId == assetId }, ClairveilErrorCode.INVALID_AMOUNT) {
            "Batch transfer outputs must use the input asset"
        }

        var seenChange = false
        var seenPadding = false
        plan.outputs.forEach { output ->
            val spendKey = output.recipient.spendPublicKey
                ?: clairveilError(ClairveilErrorCode.INVALID_ADDRESS, "Batch output recipient is missing spend public key")
            val viewKey = output.recipient.viewPublicKey
                ?: clairveilError(ClairveilErrorCode.INVALID_ADDRESS, "Batch output recipient is missing view public key")
            val matchesOwner = spendKey.x == ownerSpend.x &&
                spendKey.y == ownerSpend.y &&
                viewKey.x == ownerView.x &&
                viewKey.y == ownerView.y
            when (output.kind) {
                BatchTransferOutputKind.PAYMENT -> {
                    clairveilRequire(!seenChange && !seenPadding && output.amount > BaseUnits.ZERO, ClairveilErrorCode.INVALID_PAYLOAD) {
                        "Batch payment outputs must be a positive canonical prefix"
                    }
                }
                BatchTransferOutputKind.CHANGE -> {
                    clairveilRequire(
                        !seenChange &&
                            !seenPadding &&
                            output.amount > BaseUnits.ZERO &&
                            matchesOwner &&
                            output.disclosureOptions.policy == TransferDisclosurePolicy.ALL_PRIVATE &&
                            output.disclosureOptions.mode == UserDisclosureMode.NONE &&
                            output.disclosureOptions.targetPubKey.isEmpty(),
                        ClairveilErrorCode.INVALID_PAYLOAD
                    ) {
                        "Batch change output is not canonical"
                    }
                    seenChange = true
                }
                BatchTransferOutputKind.PADDING -> {
                    clairveilRequire(
                        output.amount.isZero() &&
                            matchesOwner &&
                            output.disclosureOptions.policy == TransferDisclosurePolicy.ALL_PRIVATE &&
                            output.disclosureOptions.mode == UserDisclosureMode.NONE &&
                            output.disclosureOptions.targetPubKey.isEmpty(),
                        ClairveilErrorCode.INVALID_PAYLOAD
                    ) {
                        "Batch padding output is not canonical"
                    }
                    seenPadding = true
                }
            }
        }
    }

    private fun buildBatchUserDisclosure(
        outputIndex: Int,
        ownerNote: ClairveilNote,
        output: PreparedBatchTransferOutput,
        commitment: Bytes32
    ): BatchDisclosureArtifacts {
        val policy = TransferDisclosurePolicy.fromWireValue(output.privacyPolicy)
        val mode = UserDisclosureMode.fromWireValue(output.disclosureMode)
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            clairveilRequire(mode == UserDisclosureMode.NONE, ClairveilErrorCode.INVALID_PAYLOAD) {
                "All-private batch output must use disclosure mode NONE"
            }
            return BatchDisclosureArtifacts(digestField = BigInteger.ZERO, digestBytes = ByteArray(0))
        }

        val note = output.note
        val selectedAmount = if (policy.disclosesAmount) note.amount.value else BigInteger.ZERO
        val selectedFromSpendX = if (policy.disclosesFrom) ownerNote.receiverSpendPubKeyX else BigInteger.ZERO
        val selectedFromSpendY = if (policy.disclosesFrom) ownerNote.receiverSpendPubKeyY else BigInteger.ZERO
        val selectedFromViewX = if (policy.disclosesFrom) ownerNote.receiverViewPubKeyX else BigInteger.ZERO
        val selectedFromViewY = if (policy.disclosesFrom) ownerNote.receiverViewPubKeyY else BigInteger.ZERO
        val selectedToSpendX = if (policy.disclosesTo) note.receiverSpendPubKeyX else BigInteger.ZERO
        val selectedToSpendY = if (policy.disclosesTo) note.receiverSpendPubKeyY else BigInteger.ZERO
        val selectedToViewX = if (policy.disclosesTo) note.receiverViewPubKeyX else BigInteger.ZERO
        val selectedToViewY = if (policy.disclosesTo) note.receiverViewPubKeyY else BigInteger.ZERO
        val digest = BatchTransferContractsV1.userDisclosureDigest(
            outputIndex = outputIndex,
            commitment = BigInteger(1, commitment.toByteArray()),
            policy = policy,
            selectedAmount = selectedAmount,
            selectedFromSpendX = selectedFromSpendX,
            selectedFromSpendY = selectedFromSpendY,
            selectedFromViewX = selectedFromViewX,
            selectedFromViewY = selectedFromViewY,
            selectedToSpendX = selectedToSpendX,
            selectedToSpendY = selectedToSpendY,
            selectedToViewX = selectedToViewX,
            selectedToViewY = selectedToViewY,
            assetId = note.assetField,
            blinding = output.userDisclosureBlinding
        )
        val plaintext = FixedPayloadV1.encodeDisclosurePlaintextV1(
            DisclosurePlaintextV1(
                plane = DisclosurePlaintextPlane.USER,
                outputIndex = outputIndex,
                policy = policy.wireValue.toLong(),
                disclosedFieldBitmap = policy.wireValue.toLong(),
                commitment = BigInteger(1, commitment.toByteArray()),
                amount = selectedAmount,
                assetId = note.assetField,
                senderSpendKeyX = selectedFromSpendX,
                senderSpendKeyY = selectedFromSpendY,
                senderViewKeyX = selectedFromViewX,
                senderViewKeyY = selectedFromViewY,
                recipientSpendKeyX = selectedToSpendX,
                recipientSpendKeyY = selectedToSpendY,
                recipientViewKeyX = selectedToViewX,
                recipientViewKeyY = selectedToViewY,
                disclosureBlinding = output.userDisclosureBlinding
            )
        )
        val digestBytes = GoClairveilCompat.canonicalBytes(digest)
        val payload = when (mode) {
            UserDisclosureMode.PUBLIC -> plaintext
            UserDisclosureMode.RECIPIENT_ENCRYPTED -> {
                val target = GoClairveilCompat.decodePoint(output.disclosureTargetPubKey)
                FixedPayloadV1.wrapEncryptedEnvelope(
                    kind = EncryptedEnvelopeKindV1.USER_DISCLOSURE,
                    cipherText = GoClairveilCompat.asymEncrypt(plaintext, target)
                )
            }
            UserDisclosureMode.NONE -> clairveilError(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Non-private batch user disclosure must use PUBLIC or RECIPIENT_ENCRYPTED mode"
            )
        }
        return BatchDisclosureArtifacts(
            digestField = digest,
            digestBytes = digestBytes,
            targetPubKey = output.disclosureTargetPubKey.copyOf(),
            payload = payload
        )
    }

    private fun buildBatchFullDisclosure(
        outputIndex: Int,
        ownerNote: ClairveilNote,
        output: PreparedBatchTransferOutput,
        commitment: Bytes32
    ): BatchDisclosureArtifacts {
        val note = output.note
        val digest = BatchTransferContractsV1.fullDisclosureDigest(
            outputIndex = outputIndex,
            commitment = BigInteger(1, commitment.toByteArray()),
            amount = note.amount.value,
            assetId = note.assetField,
            senderSpendKeyX = ownerNote.receiverSpendPubKeyX,
            senderSpendKeyY = ownerNote.receiverSpendPubKeyY,
            senderViewKeyX = ownerNote.receiverViewPubKeyX,
            senderViewKeyY = ownerNote.receiverViewPubKeyY,
            recipientSpendKeyX = note.receiverSpendPubKeyX,
            recipientSpendKeyY = note.receiverSpendPubKeyY,
            recipientViewKeyX = note.receiverViewPubKeyX,
            recipientViewKeyY = note.receiverViewPubKeyY,
            blinding = output.fullDisclosureBlinding
        )
        val plaintext = FixedPayloadV1.encodeDisclosurePlaintextV1(
            DisclosurePlaintextV1(
                plane = DisclosurePlaintextPlane.FULL,
                outputIndex = outputIndex,
                policy = 0xffff_ffffL,
                disclosedFieldBitmap = TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue.toLong(),
                commitment = BigInteger(1, commitment.toByteArray()),
                amount = note.amount.value,
                assetId = note.assetField,
                senderSpendKeyX = ownerNote.receiverSpendPubKeyX,
                senderSpendKeyY = ownerNote.receiverSpendPubKeyY,
                senderViewKeyX = ownerNote.receiverViewPubKeyX,
                senderViewKeyY = ownerNote.receiverViewPubKeyY,
                recipientSpendKeyX = note.receiverSpendPubKeyX,
                recipientSpendKeyY = note.receiverSpendPubKeyY,
                recipientViewKeyX = note.receiverViewPubKeyX,
                recipientViewKeyY = note.receiverViewPubKeyY,
                disclosureBlinding = output.fullDisclosureBlinding
            )
        )
        return BatchDisclosureArtifacts(
            digestField = digest,
            digestBytes = GoClairveilCompat.canonicalBytes(digest),
            plaintext = plaintext
        )
    }

    private fun freshBatchSecret(usedSecrets: MutableSet<BigInteger>): BigInteger {
        while (true) {
            val value = GoClairveilCompat.randomFieldElement()
            if (value == BigInteger.ZERO || value in usedSecrets) {
                continue
            }
            usedSecrets += value
            return value
        }
    }

    private fun MerklePath.batchHelpers(): List<Int> =
        pathHelper.takeIf { it.isNotEmpty() }
            ?: List(siblings.size) { depth -> ((leafIndex ushr depth) and 1L).toInt() }

    private fun encryptTransferNoteWithViewTag(
        note: ClairveilNote,
        outputCommitment: Bytes32,
        outputIndex: Int
    ): EncryptedTransferNote {
        val viewPoint = EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)
        val encrypted = GoClairveilCompat.asymEncryptWithViewTag(
            plaintext = ClairveilNoteCodec.encode(note),
            receiverPublicKey = viewPoint,
            outputCommitment = outputCommitment.toByteArray(),
            outputIndex = outputIndex
        )
        return EncryptedTransferNote(
            encryptedNote = EncryptedNote.fromEciesBytes(encrypted.ciphertext),
            viewTag = encrypted.viewTag
        )
    }

    private fun decryptTransferNote(encryptedNote: EncryptedNote, material: PrivacyMaterial): ClairveilNote? {
        val fullCiphertext = ClairveilNoteCodec.encodeRawEncrypted(encryptedNote)
        val viewScalar = BigInteger(1, material.viewKey.toByteArray())
        val spendScalar = BigInteger(1, material.spendKey.toByteArray())
        return listOf(viewScalar, spendScalar).firstNotNullOfOrNull { scalar ->
            try {
                decodeOwnedNote(GoClairveilCompat.asymDecrypt(fullCiphertext, scalar), material)
            } catch (_: ClairveilException) {
                null
            }
        }
    }

    private fun decodeOwnedNote(plaintext: ByteArray, material: PrivacyMaterial): ClairveilNote? =
        ClairveilNoteCodec.decode(plaintext).takeIf {
            it.receiverSpendPubKeyX == material.spendPublicKey?.x &&
                it.receiverSpendPubKeyY == material.spendPublicKey?.y &&
                it.receiverViewPubKeyX == material.viewPublicKey?.x &&
                it.receiverViewPubKeyY == material.viewPublicKey?.y
        }

    private fun buildAuditDisclosure(
        fromNote: ClairveilNote,
        recipientOutput: TransferOutput,
        assetDenom: String,
        targetPubKey: ByteArray,
        fullDisclosureBlinding: BigInteger
    ): PreparedDisclosure {
        val recipientNote = recipientOutput.note
        val digest = Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                ClairveilIntentV1.fullDisclosureDigest(
                    marker = 255,
                    outputIndex = 0,
                    commitment = recipientOutput.commitment,
                    outputNote = recipientNote,
                    fromNote = fromNote,
                    blinding = fullDisclosureBlinding
                )
            )
        )
        val plaintext = fullDisclosurePlaintext(
            plane = DisclosurePlaintextPlane.FULL,
            fromNote = fromNote,
            recipientOutput = recipientOutput,
            blinding = fullDisclosureBlinding
        )
        val rawCipherText = GoClairveilCompat.asymEncrypt(plaintext, GoClairveilCompat.decodePoint(targetPubKey))
        return PreparedDisclosure(
            digest = digest,
            targetPubKey = targetPubKey,
            payload = FixedPayloadV1.wrapEncryptedEnvelope(EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE, rawCipherText)
        )
    }

    private fun buildUserDisclosure(
        fromNote: ClairveilNote,
        recipientOutput: TransferOutput,
        assetDenom: String,
        options: TransferDisclosureOptions,
        userDisclosureBlinding: BigInteger
    ): PreparedDisclosure {
        if (options.policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            return PreparedDisclosure(digest = null)
        }

        val recipientNote = recipientOutput.note
        val digest = Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                ClairveilIntentV1.userDisclosureDigest(
                    outputIndex = 0,
                    commitment = recipientOutput.commitment,
                    policy = options.policy,
                    outputNote = recipientNote,
                    fromNote = fromNote,
                    blinding = userDisclosureBlinding
                )
            )
        )
        val plaintext = userDisclosurePlaintext(
            policy = options.policy,
            fromNote = fromNote,
            recipientOutput = recipientOutput,
            blinding = userDisclosureBlinding
        )
        val payloadBytes = when (options.mode) {
            UserDisclosureMode.PUBLIC -> plaintext
            UserDisclosureMode.RECIPIENT_ENCRYPTED -> {
                val rawCipherText = GoClairveilCompat.asymEncrypt(
                    plaintext,
                    GoClairveilCompat.decodePoint(options.targetPubKey)
                )
                FixedPayloadV1.wrapEncryptedEnvelope(EncryptedEnvelopeKindV1.USER_DISCLOSURE, rawCipherText)
            }
            UserDisclosureMode.NONE -> clairveilError(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "User disclosure mode NONE is only valid for all-private transfers"
            )
        }
        return PreparedDisclosure(
            digest = digest,
            targetPubKey = options.targetPubKey.copyOf(),
            payload = payloadBytes
        )
    }

    private fun buildSelfViewDisclosure(
        fromNote: ClairveilNote,
        recipientOutput: TransferOutput,
        assetDenom: String,
        targetPubKey: ByteArray,
        fullDisclosureBlinding: BigInteger
    ): PreparedDisclosure {
        val recipientNote = recipientOutput.note
        val digest = Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                ClairveilIntentV1.fullDisclosureDigest(
                    marker = 255,
                    outputIndex = 0,
                    commitment = recipientOutput.commitment,
                    outputNote = recipientNote,
                    fromNote = fromNote,
                    blinding = fullDisclosureBlinding
                )
            )
        )
        val plaintext = fullDisclosurePlaintext(
            plane = DisclosurePlaintextPlane.FULL,
            fromNote = fromNote,
            recipientOutput = recipientOutput,
            blinding = fullDisclosureBlinding
        )
        val rawCipherText = GoClairveilCompat.asymEncrypt(plaintext, GoClairveilCompat.decodePoint(targetPubKey))
        return PreparedDisclosure(
            digest = digest,
            payload = FixedPayloadV1.wrapEncryptedEnvelope(EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE, rawCipherText)
        )
    }

    private fun buildDisclosurePayloadJson(
        plane: String,
        policy: Int,
        recipientOutput: TransferOutput,
        disclosureDigest: Bytes32,
        assetDenom: String,
        amount: BaseUnits? = null,
        assetField: BigInteger? = null,
        fromShieldedAddress: String? = null,
        toShieldedAddress: String? = null
    ): ByteArray = buildString {
        append('{')
        append("\"version\":\"v4\"")
        append(",\"plane\":\"").append(plane).append('"')
        append(",\"policy\":").append(policy)
        append(",\"output_index\":0")
        append(",\"commitment_hex\":\"").append(recipientOutput.commitment.toHex()).append('"')
        append(",\"disclosure_digest_hex\":\"").append(disclosureDigest.toHex()).append('"')
        if (amount != null && assetField != null) {
            append(",\"amount\":\"").append(amount.value).append('"')
            append(",\"asset_id_hex\":\"").append(GoClairveilCompat.canonicalHex(assetField)).append('"')
            append(",\"asset_denom\":\"").append(escapeJson(assetDenom)).append('"')
        }
        if (fromShieldedAddress != null) {
            append(",\"from_shielded_address\":\"").append(escapeJson(fromShieldedAddress)).append('"')
        }
        if (toShieldedAddress != null) {
            append(",\"to_shielded_address\":\"").append(escapeJson(toShieldedAddress)).append('"')
        }
        append('}')
    }.encodeToByteArray()

    private fun userDisclosurePlaintext(
        policy: TransferDisclosurePolicy,
        fromNote: ClairveilNote,
        recipientOutput: TransferOutput,
        blinding: BigInteger
    ): ByteArray {
        val recipientNote = recipientOutput.note
        return FixedPayloadV1.encodeDisclosurePlaintextV1(
            DisclosurePlaintextV1(
                plane = DisclosurePlaintextPlane.USER,
                outputIndex = 0,
                policy = policy.wireValue.toLong(),
                disclosedFieldBitmap = policy.wireValue.toLong(),
                commitment = BigInteger(1, recipientOutput.commitment.toByteArray()),
                amount = if (policy.disclosesAmount) recipientNote.amount.value else BigInteger.ZERO,
                assetId = recipientNote.assetField,
                senderSpendKeyX = if (policy.disclosesFrom) fromNote.receiverSpendPubKeyX else BigInteger.ZERO,
                senderSpendKeyY = if (policy.disclosesFrom) fromNote.receiverSpendPubKeyY else BigInteger.ZERO,
                senderViewKeyX = if (policy.disclosesFrom) fromNote.receiverViewPubKeyX else BigInteger.ZERO,
                senderViewKeyY = if (policy.disclosesFrom) fromNote.receiverViewPubKeyY else BigInteger.ZERO,
                recipientSpendKeyX = if (policy.disclosesTo) recipientNote.receiverSpendPubKeyX else BigInteger.ZERO,
                recipientSpendKeyY = if (policy.disclosesTo) recipientNote.receiverSpendPubKeyY else BigInteger.ZERO,
                recipientViewKeyX = if (policy.disclosesTo) recipientNote.receiverViewPubKeyX else BigInteger.ZERO,
                recipientViewKeyY = if (policy.disclosesTo) recipientNote.receiverViewPubKeyY else BigInteger.ZERO,
                disclosureBlinding = blinding
            )
        )
    }

    private fun fullDisclosurePlaintext(
        plane: DisclosurePlaintextPlane,
        fromNote: ClairveilNote,
        recipientOutput: TransferOutput,
        blinding: BigInteger
    ): ByteArray {
        val recipientNote = recipientOutput.note
        return FixedPayloadV1.encodeDisclosurePlaintextV1(
            DisclosurePlaintextV1(
                plane = plane,
                outputIndex = 0,
                policy = 0xffff_ffffL,
                disclosedFieldBitmap = TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue.toLong(),
                commitment = BigInteger(1, recipientOutput.commitment.toByteArray()),
                amount = recipientNote.amount.value,
                assetId = recipientNote.assetField,
                senderSpendKeyX = fromNote.receiverSpendPubKeyX,
                senderSpendKeyY = fromNote.receiverSpendPubKeyY,
                senderViewKeyX = fromNote.receiverViewPubKeyX,
                senderViewKeyY = fromNote.receiverViewPubKeyY,
                recipientSpendKeyX = recipientNote.receiverSpendPubKeyX,
                recipientSpendKeyY = recipientNote.receiverSpendPubKeyY,
                recipientViewKeyX = recipientNote.receiverViewPubKeyX,
                recipientViewKeyY = recipientNote.receiverViewPubKeyY,
                disclosureBlinding = blinding
            )
        )
    }

    private fun decodeEncryptedBatchFullDisclosure(
        outputIndex: Int,
        payload: ByteArray,
        disclosureKey: Bytes32,
        expectedPlane: DisclosurePlane,
        onChainDisclosureDigest: Bytes32?
    ): DecodedDisclosureV4 {
        clairveilRequire(payload.isNotEmpty(), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Batch ${expectedPlane.wireValue} disclosure payload must not be empty"
        }
        val rawCipherText = unwrapDisclosureCipherText(payload, expectedPlane)
        val plaintext = try {
            GoClairveilCompat.asymDecrypt(
                ciphertext = rawCipherText,
                privateScalar = BigInteger(1, disclosureKey.toByteArray())
            )
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Failed to decrypt batch disclosure payload", error)
        }
        return decodeBatchDisclosurePlaintext(
            plaintext = plaintext,
            expectedPlane = expectedPlane,
            expectedOutputIndex = outputIndex,
            onChainDisclosureDigest = onChainDisclosureDigest
        )
    }

    private fun decodeBatchDisclosurePlaintext(
        plaintext: ByteArray,
        expectedPlane: DisclosurePlane,
        expectedOutputIndex: Int,
        onChainDisclosureDigest: Bytes32?
    ): DecodedDisclosureV4 {
        clairveilRequire(FixedPayloadV1.isDisclosurePlaintextV1(plaintext), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Batch disclosure payload must use DisclosurePlaintextV1"
        }
        val payload = decodeFixedBatchDisclosurePayload(plaintext, expectedPlane)
        requireDisclosurePlane(payload, expectedPlane)
        clairveilRequire(payload.outputIndex == expectedOutputIndex, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Batch disclosure output index mismatch: expected $expectedOutputIndex, got ${payload.outputIndex}"
        }
        return DecodedDisclosureV4(
            payload = payload,
            verification = verifyBatchDisclosurePayload(payload, onChainDisclosureDigest)
        )
    }

    private fun decodeFixedDisclosurePayload(
        plaintext: ByteArray,
        preferredFullPlane: DisclosurePlane
    ): DisclosureV4Payload {
        val payload = FixedPayloadV1.decodeDisclosurePlaintextV1(plaintext)
        val full = payload.plane == DisclosurePlaintextPlane.FULL
        val policy = if (full) {
            TransferDisclosurePolicy.AMOUNT_FROM_TO
        } else {
            TransferDisclosurePolicy.fromWireValue(payload.policy.toInt())
        }
        val fromAddress = if (full || policy.disclosesFrom) {
            disclosureAddressFromFields(
                payload.senderSpendKeyX,
                payload.senderSpendKeyY,
                payload.senderViewKeyX,
                payload.senderViewKeyY
            )
        } else {
            null
        }
        val toAddress = if (full || policy.disclosesTo) {
            disclosureAddressFromFields(
                payload.recipientSpendKeyX,
                payload.recipientSpendKeyY,
                payload.recipientViewKeyX,
                payload.recipientViewKeyY
            )
        } else {
            null
        }
        val assetId = Bytes32.from(GoClairveilCompat.canonicalBytes(payload.assetId))
        val assetDenom = GoClairveilCompat.denomFromAssetField(payload.assetId)
        val disclosureBlinding = Bytes32.from(GoClairveilCompat.canonicalBytes(payload.disclosureBlinding))
        val digest = if (full) {
            ClairveilIntentV1.fullDisclosureDigestRaw(
                marker = 255,
                outputIndex = payload.outputIndex,
                commitment = payload.commitment,
                amount = payload.amount,
                assetId = payload.assetId,
                senderSpendKeyX = payload.senderSpendKeyX,
                senderSpendKeyY = payload.senderSpendKeyY,
                senderViewKeyX = payload.senderViewKeyX,
                senderViewKeyY = payload.senderViewKeyY,
                recipientSpendKeyX = payload.recipientSpendKeyX,
                recipientSpendKeyY = payload.recipientSpendKeyY,
                recipientViewKeyX = payload.recipientViewKeyX,
                recipientViewKeyY = payload.recipientViewKeyY,
                blinding = payload.disclosureBlinding
            )
        } else {
            ClairveilIntentV1.userDisclosureDigestRaw(
                outputIndex = payload.outputIndex,
                commitment = payload.commitment,
                policy = policy,
                selectedAmount = payload.amount,
                selectedAssetId = payload.assetId,
                selectedFromSpendX = payload.senderSpendKeyX,
                selectedFromSpendY = payload.senderSpendKeyY,
                selectedFromViewX = payload.senderViewKeyX,
                selectedFromViewY = payload.senderViewKeyY,
                selectedToSpendX = payload.recipientSpendKeyX,
                selectedToSpendY = payload.recipientSpendKeyY,
                selectedToViewX = payload.recipientViewKeyX,
                selectedToViewY = payload.recipientViewKeyY,
                blinding = payload.disclosureBlinding
            )
        }
        return DisclosureV4Payload(
            plane = if (full) preferredFullPlane else DisclosurePlane.USER,
            policy = policy.wireValue,
            outputIndex = payload.outputIndex,
            commitment = Bytes32.from(GoClairveilCompat.canonicalBytes(payload.commitment)),
            disclosureDigest = Bytes32.from(GoClairveilCompat.canonicalBytes(digest)),
            amount = BaseUnits(payload.amount).takeIf { full || policy.disclosesAmount },
            assetId = assetId,
            assetDenom = assetDenom,
            fromShieldedAddress = fromAddress,
            toShieldedAddress = toAddress,
            disclosureBlinding = disclosureBlinding
        )
    }

    private fun decodeFixedBatchDisclosurePayload(
        plaintext: ByteArray,
        preferredFullPlane: DisclosurePlane
    ): DisclosureV4Payload {
        val payload = FixedPayloadV1.decodeDisclosurePlaintextV1(plaintext)
        val full = payload.plane == DisclosurePlaintextPlane.FULL
        val policy = if (full) {
            TransferDisclosurePolicy.AMOUNT_FROM_TO
        } else {
            TransferDisclosurePolicy.fromWireValue(payload.policy.toInt())
        }
        val fromAddress = if (full || policy.disclosesFrom) {
            disclosureAddressFromFields(
                payload.senderSpendKeyX,
                payload.senderSpendKeyY,
                payload.senderViewKeyX,
                payload.senderViewKeyY
            )
        } else {
            null
        }
        val toAddress = if (full || policy.disclosesTo) {
            disclosureAddressFromFields(
                payload.recipientSpendKeyX,
                payload.recipientSpendKeyY,
                payload.recipientViewKeyX,
                payload.recipientViewKeyY
            )
        } else {
            null
        }
        val digest = if (full) {
            BatchTransferContractsV1.fullDisclosureDigest(
                outputIndex = payload.outputIndex,
                commitment = payload.commitment,
                amount = payload.amount,
                assetId = payload.assetId,
                senderSpendKeyX = payload.senderSpendKeyX,
                senderSpendKeyY = payload.senderSpendKeyY,
                senderViewKeyX = payload.senderViewKeyX,
                senderViewKeyY = payload.senderViewKeyY,
                recipientSpendKeyX = payload.recipientSpendKeyX,
                recipientSpendKeyY = payload.recipientSpendKeyY,
                recipientViewKeyX = payload.recipientViewKeyX,
                recipientViewKeyY = payload.recipientViewKeyY,
                blinding = payload.disclosureBlinding
            )
        } else {
            BatchTransferContractsV1.userDisclosureDigest(
                outputIndex = payload.outputIndex,
                commitment = payload.commitment,
                policy = policy,
                selectedAmount = payload.amount,
                selectedFromSpendX = payload.senderSpendKeyX,
                selectedFromSpendY = payload.senderSpendKeyY,
                selectedFromViewX = payload.senderViewKeyX,
                selectedFromViewY = payload.senderViewKeyY,
                selectedToSpendX = payload.recipientSpendKeyX,
                selectedToSpendY = payload.recipientSpendKeyY,
                selectedToViewX = payload.recipientViewKeyX,
                selectedToViewY = payload.recipientViewKeyY,
                assetId = payload.assetId,
                blinding = payload.disclosureBlinding
            )
        }
        return DisclosureV4Payload(
            plane = if (full) preferredFullPlane else DisclosurePlane.USER,
            policy = policy.wireValue,
            outputIndex = payload.outputIndex,
            commitment = Bytes32.from(GoClairveilCompat.canonicalBytes(payload.commitment)),
            disclosureDigest = Bytes32.from(GoClairveilCompat.canonicalBytes(digest)),
            amount = BaseUnits(payload.amount).takeIf { full || policy.disclosesAmount },
            assetId = Bytes32.from(GoClairveilCompat.canonicalBytes(payload.assetId)),
            assetDenom = GoClairveilCompat.denomFromAssetField(payload.assetId),
            fromShieldedAddress = fromAddress,
            toShieldedAddress = toAddress,
            disclosureBlinding = Bytes32.from(GoClairveilCompat.canonicalBytes(payload.disclosureBlinding))
        )
    }

    private fun disclosureAddressFromFields(
        spendX: BigInteger,
        spendY: BigInteger,
        viewX: BigInteger,
        viewY: BigInteger
    ): String? {
        if (listOf(spendX, spendY, viewX, viewY).all { it == BigInteger.ZERO }) return null
        return ShieldedAddressCodec.encode(
            prefix = "clairs",
            spendPublicKey = EdwardsPoint(spendX, spendY),
            viewPublicKey = EdwardsPoint(viewX, viewY),
            depositEncryptionSeed = null
        ).encoded
    }

    private fun unwrapDisclosureCipherText(
        cipherText: ByteArray,
        expectedPlane: DisclosurePlane? = null
    ): ByteArray {
        val preferred = when (expectedPlane) {
            DisclosurePlane.USER -> listOf(EncryptedEnvelopeKindV1.USER_DISCLOSURE)
            DisclosurePlane.AUDIT -> listOf(EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE)
            DisclosurePlane.SELF_VIEW -> listOf(EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE)
            null -> listOf(
                EncryptedEnvelopeKindV1.USER_DISCLOSURE,
                EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE,
                EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE
            )
        }
        return preferred.firstNotNullOfOrNull { kind ->
            FixedPayloadV1.tryUnwrapEncryptedEnvelope(cipherText, kind)
        } ?: cipherText
    }

    private fun randomDisclosureBlinding(
        outputRandomness: BigInteger,
        forbidden: List<BigInteger> = emptyList()
    ): BigInteger {
        while (true) {
            val value = GoClairveilCompat.randomFieldElement()
            if (value == BigInteger.ZERO || value == outputRandomness || forbidden.any { it != BigInteger.ZERO && it == value }) {
                continue
            }
            return value
        }
    }

    private fun decodePublicDisclosure(
        preparedDisclosure: PreparedDisclosure,
        expectedPlane: DisclosurePlane,
        onChainDisclosureDigest: Bytes32?
    ): DecodedDisclosureV4 {
        clairveilRequire(preparedDisclosure.payload.isNotEmpty(), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure payload must not be empty"
        }
        val payload = decodeDisclosurePayload(preparedDisclosure.payload, preferredFullPlane = expectedPlane)
        requireDisclosurePlane(payload, expectedPlane)
        return DecodedDisclosureV4(
            payload = payload,
            verification = verifyDisclosurePayload(payload, onChainDisclosureDigest)
        )
    }

    private fun decryptDisclosure(
        preparedDisclosure: PreparedDisclosure,
        disclosureKey: Bytes32,
        expectedPlane: DisclosurePlane,
        onChainDisclosureDigest: Bytes32?
    ): DecodedDisclosureV4 {
        clairveilRequire(preparedDisclosure.payload.isNotEmpty(), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure payload must not be empty"
        }
        val rawCipherText = unwrapDisclosureCipherText(preparedDisclosure.payload, expectedPlane)
        val plaintext = try {
            GoClairveilCompat.asymDecrypt(
                ciphertext = rawCipherText,
                privateScalar = BigInteger(1, disclosureKey.toByteArray())
            )
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Failed to decrypt disclosure payload", error)
        }
        val payload = decodeDisclosurePayload(plaintext, preferredFullPlane = expectedPlane)
        requireDisclosurePlane(payload, expectedPlane)
        return DecodedDisclosureV4(
            payload = payload,
            verification = verifyDisclosurePayload(payload, onChainDisclosureDigest)
        )
    }

    private fun requireDisclosurePlane(payload: DisclosureV4Payload, expectedPlane: DisclosurePlane) {
        clairveilRequire(payload.plane == expectedPlane, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure plane mismatch: expected ${expectedPlane.wireValue}, got ${payload.plane.wireValue}"
        }
    }

    private fun computeExpectedDisclosureDigest(payload: DisclosureV4Payload): Pair<Bytes32, Boolean> {
        val amountAsset = disclosureAmountAndAsset(payload)
        val fromAddress = disclosureShieldedAddress(payload.fromShieldedAddress, "from")
        val toAddress = disclosureShieldedAddress(payload.toShieldedAddress, "to")
        val outputIndex = BigInteger.valueOf(payload.outputIndex.toLong())
        val commitment = BigInteger(1, payload.commitment.toByteArray())
        val blinding = payload.disclosureBlinding?.let { BigInteger(1, it.toByteArray()) }

        val digest = when (payload.plane) {
            DisclosurePlane.AUDIT -> {
                val amount = amountAsset.amount?.value ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Audit disclosure requires amount and asset fields"
                )
                val assetId = amountAsset.assetId ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Audit disclosure requires amount and asset fields"
                )
                val from = fromAddress ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Audit disclosure requires the full sender shielded address"
                )
                val to = toAddress ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Audit disclosure requires the full recipient shielded address"
                )
                ClairveilIntentV1.fullDisclosureDigestRaw(
                    marker = 255,
                    outputIndex = outputIndex.toInt(),
                    commitment = commitment,
                    amount = amount,
                    assetId = assetId,
                    senderSpendKeyX = spendPubKeyX(from),
                    senderSpendKeyY = spendPubKeyY(from),
                    senderViewKeyX = viewPubKeyX(from),
                    senderViewKeyY = viewPubKeyY(from),
                    recipientSpendKeyX = spendPubKeyX(to),
                    recipientSpendKeyY = spendPubKeyY(to),
                    recipientViewKeyX = viewPubKeyX(to),
                    recipientViewKeyY = viewPubKeyY(to),
                    blinding = blinding ?: throw ClairveilException(
                        ClairveilErrorCode.INVALID_DISCLOSURE,
                        "Full disclosure digest verification requires disclosure blinding"
                    )
                )
            }

            DisclosurePlane.SELF_VIEW -> {
                val amount = amountAsset.amount?.value ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Self-view disclosure requires amount and asset fields"
                )
                val assetId = amountAsset.assetId ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Self-view disclosure requires amount and asset fields"
                )
                val from = fromAddress ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Self-view disclosure requires the full sender shielded address"
                )
                val to = toAddress ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Self-view disclosure requires the full recipient shielded address"
                )
                ClairveilIntentV1.fullDisclosureDigestRaw(
                    marker = 255,
                    outputIndex = outputIndex.toInt(),
                    commitment = commitment,
                    amount = amount,
                    assetId = assetId,
                    senderSpendKeyX = spendPubKeyX(from),
                    senderSpendKeyY = spendPubKeyY(from),
                    senderViewKeyX = viewPubKeyX(from),
                    senderViewKeyY = viewPubKeyY(from),
                    recipientSpendKeyX = spendPubKeyX(to),
                    recipientSpendKeyY = spendPubKeyY(to),
                    recipientViewKeyX = viewPubKeyX(to),
                    recipientViewKeyY = viewPubKeyY(to),
                    blinding = blinding ?: throw ClairveilException(
                        ClairveilErrorCode.INVALID_DISCLOSURE,
                        "Full disclosure digest verification requires disclosure blinding"
                    )
                )
            }

            DisclosurePlane.USER -> {
                val policy = TransferDisclosurePolicy.fromWireValue(payload.policy)
                ClairveilIntentV1.userDisclosureDigestRaw(
                    outputIndex = outputIndex.toInt(),
                    commitment = commitment,
                    policy = policy,
                    selectedAmount = if (policy.disclosesAmount) {
                        amountAsset.amount?.value ?: clairveilError(
                            ClairveilErrorCode.INVALID_DISCLOSURE,
                            "Amount disclosure requires amount and asset fields"
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    selectedAssetId = amountAsset.assetId ?: BigInteger.ZERO,
                    selectedFromSpendX = if (policy.disclosesFrom) spendPubKeyX(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedFromSpendY = if (policy.disclosesFrom) spendPubKeyY(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedFromViewX = if (policy.disclosesFrom) viewPubKeyX(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedFromViewY = if (policy.disclosesFrom) viewPubKeyY(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedToSpendX = if (policy.disclosesTo) spendPubKeyX(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    selectedToSpendY = if (policy.disclosesTo) spendPubKeyY(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    selectedToViewX = if (policy.disclosesTo) viewPubKeyX(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    selectedToViewY = if (policy.disclosesTo) viewPubKeyY(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    blinding = blinding ?: throw ClairveilException(
                        ClairveilErrorCode.INVALID_DISCLOSURE,
                        "User disclosure digest verification requires disclosure blinding"
                    )
                )
            }
        }

        return Bytes32.from(GoClairveilCompat.canonicalBytes(digest)) to amountAsset.assetDenomVerified
    }

    private fun computeExpectedBatchDisclosureDigest(payload: DisclosureV4Payload): Pair<Bytes32, Boolean> {
        val amountAsset = disclosureAmountAndAsset(payload)
        val fromAddress = disclosureShieldedAddress(payload.fromShieldedAddress, "from")
        val toAddress = disclosureShieldedAddress(payload.toShieldedAddress, "to")
        val commitment = BigInteger(1, payload.commitment.toByteArray())
        val blinding = payload.disclosureBlinding?.let { BigInteger(1, it.toByteArray()) }
            ?: clairveilError(
                ClairveilErrorCode.INVALID_DISCLOSURE,
                "Batch disclosure digest verification requires disclosure blinding"
            )

        val digest = when (payload.plane) {
            DisclosurePlane.AUDIT,
            DisclosurePlane.SELF_VIEW -> {
                val amount = amountAsset.amount?.value ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Batch full disclosure requires amount and asset fields"
                )
                val assetId = amountAsset.assetId ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Batch full disclosure requires amount and asset fields"
                )
                val from = fromAddress ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Batch full disclosure requires the full sender shielded address"
                )
                val to = toAddress ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Batch full disclosure requires the full recipient shielded address"
                )
                BatchTransferContractsV1.fullDisclosureDigest(
                    outputIndex = payload.outputIndex,
                    commitment = commitment,
                    amount = amount,
                    assetId = assetId,
                    senderSpendKeyX = spendPubKeyX(from),
                    senderSpendKeyY = spendPubKeyY(from),
                    senderViewKeyX = viewPubKeyX(from),
                    senderViewKeyY = viewPubKeyY(from),
                    recipientSpendKeyX = spendPubKeyX(to),
                    recipientSpendKeyY = spendPubKeyY(to),
                    recipientViewKeyX = viewPubKeyX(to),
                    recipientViewKeyY = viewPubKeyY(to),
                    blinding = blinding
                )
            }

            DisclosurePlane.USER -> {
                val policy = TransferDisclosurePolicy.fromWireValue(payload.policy)
                val assetId = amountAsset.assetId ?: clairveilError(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Batch user disclosure requires asset_id_hex"
                )
                BatchTransferContractsV1.userDisclosureDigest(
                    outputIndex = payload.outputIndex,
                    commitment = commitment,
                    policy = policy,
                    selectedAmount = if (policy.disclosesAmount) {
                        amountAsset.amount?.value ?: clairveilError(
                            ClairveilErrorCode.INVALID_DISCLOSURE,
                            "Batch amount disclosure requires amount"
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    selectedFromSpendX = if (policy.disclosesFrom) spendPubKeyX(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedFromSpendY = if (policy.disclosesFrom) spendPubKeyY(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedFromViewX = if (policy.disclosesFrom) viewPubKeyX(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedFromViewY = if (policy.disclosesFrom) viewPubKeyY(fromAddress ?: missingDisclosureAddress("from")) else BigInteger.ZERO,
                    selectedToSpendX = if (policy.disclosesTo) spendPubKeyX(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    selectedToSpendY = if (policy.disclosesTo) spendPubKeyY(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    selectedToViewX = if (policy.disclosesTo) viewPubKeyX(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    selectedToViewY = if (policy.disclosesTo) viewPubKeyY(toAddress ?: missingDisclosureAddress("to")) else BigInteger.ZERO,
                    assetId = assetId,
                    blinding = blinding
                )
            }
        }

        return Bytes32.from(GoClairveilCompat.canonicalBytes(digest)) to amountAsset.assetDenomVerified
    }

    private fun disclosureAmountAndAsset(payload: DisclosureV4Payload): DecodedDisclosureAmountAsset {
        val amount = payload.amount
        val assetId = payload.assetId
        val assetDenom = payload.assetDenom
        if (amount == null && assetId == null && assetDenom == null) {
            return DecodedDisclosureAmountAsset()
        }
        if (amount != null && assetId == null) {
            clairveilError(
                ClairveilErrorCode.INVALID_DISCLOSURE,
                "Amount disclosure payload must include amount and asset_id_hex together"
            )
        }
        if (assetId == null) {
            return DecodedDisclosureAmountAsset(amount = amount)
        }
        val expectedAssetId = assetDenom?.let(GoClairveilCompat::assetIdField)
        val actualAssetId = BigInteger(1, assetId.toByteArray())
        if (expectedAssetId != null) {
            clairveilRequire(actualAssetId == expectedAssetId, ClairveilErrorCode.INVALID_DISCLOSURE) {
                "Asset denom \"$assetDenom\" does not match asset_id_hex ${assetId.toHex()}"
            }
        }
        return DecodedDisclosureAmountAsset(
            amount = amount,
            assetId = actualAssetId,
            assetDenomVerified = expectedAssetId != null
        )
    }

    private fun missingDisclosureAddress(label: String): Nothing =
        clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "${label.replaceFirstChar { it.uppercase() }} disclosure requires the full shielded address")

    private fun disclosureShieldedAddress(address: String?, label: String): ShieldedAddress? {
        val normalized = address?.trim().orEmpty()
        if (normalized.isEmpty()) return null
        val decoded = try {
            ShieldedAddressCodec.decode(normalized)
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Invalid $label shielded address", error)
        }
        clairveilRequire(decoded.spendPublicKey != null && decoded.viewPublicKey != null, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Shielded address for $label disclosure is missing public keys"
        }
        return decoded
    }

    private fun spendPubKeyX(address: ShieldedAddress): BigInteger = address.spendPublicKey!!.x

    private fun spendPubKeyY(address: ShieldedAddress): BigInteger = address.spendPublicKey!!.y

    private fun viewPubKeyX(address: ShieldedAddress): BigInteger = address.viewPublicKey!!.x

    private fun viewPubKeyY(address: ShieldedAddress): BigInteger = address.viewPublicKey!!.y

    private fun decodeCanonicalBytes32(value: String, label: String): Bytes32 =
        Bytes32.from(decodeCanonicalHex(value, label, expectedSize = Bytes32.SIZE))

    private fun decodeCanonicalHex(
        value: String,
        label: String,
        expectedSize: Int? = null
    ): ByteArray {
        val normalized = value.trim()
        clairveilRequire(normalized.isNotEmpty(), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "$label must not be blank"
        }
        val decoded = try {
            Hex.decode(normalized)
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Invalid $label hex", error)
        }
        if (expectedSize != null) {
            clairveilRequire(decoded.size == expectedSize, ClairveilErrorCode.INVALID_DISCLOSURE) {
                "$label must be $expectedSize bytes"
            }
        }
        clairveilRequire(normalized == Hex.encode(decoded), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "$label must be lowercase canonical hex without 0x prefix"
        }
        return decoded
    }

    private fun parseCanonicalDisclosureAmount(value: String): BaseUnits {
        val normalized = value.trim()
        clairveilRequire(normalized == value, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure amount must not contain surrounding whitespace"
        }
        val amount = try {
            BaseUnits.parse(normalized)
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Invalid disclosure amount", error)
        }
        clairveilRequire(amount.value.toString() == normalized, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure amount must be a canonical decimal string"
        }
        return amount
    }

    private fun escapeJson(value: String): String =
        buildString {
            value.forEach { char ->
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000c' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(char)
                }
            }
        }

    private data class EncryptedTransferNote(
        val encryptedNote: EncryptedNote,
        val viewTag: ByteArray
    )

    private data class DecodedDisclosureAmountAsset(
        val amount: BaseUnits? = null,
        val assetId: BigInteger? = null,
        val assetDenomVerified: Boolean = false
    )

    public companion object {
        public fun buildRootSigningMessage(address: String, transparentPubKey: ByteArray): ByteArray =
            GoClairveilCompat.buildRootSigningMessage(address, transparentPubKey)

        public fun computeRootSeed(
            address: String,
            transparentPubKey: ByteArray,
            signature: ByteArray
        ): ByteArray = GoClairveilCompat.computeRootSeed(address, transparentPubKey, signature)
    }
}
