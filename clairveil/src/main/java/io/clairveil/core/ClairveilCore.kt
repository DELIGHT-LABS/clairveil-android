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
            assetField = GoClairveilCompat.hashString(assetId.value),
            randomness = randomness
        )
    }

    public fun noteCommitment(note: ClairveilNote): Bytes32 {
        return Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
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
        return Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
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
                GoClairveilCompat.asymDecrypt(
                    ciphertext = preparedDisclosure.payload,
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

    public fun decodeDisclosurePayloadJson(payloadJson: ByteArray): DisclosureV4Payload {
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
            toShieldedAddress = json.optString("to_shielded_address").takeIf { it.isNotBlank() }
        )
    }

    public fun decodeDisclosurePayloadHex(payloadHex: String): DisclosureV4Payload =
        decodeDisclosurePayloadJson(decodeCanonicalHex(payloadHex, "disclosure payload"))

    public fun decryptDisclosurePayload(cipherText: ByteArray, disclosureKey: Bytes32): DisclosureV4Payload {
        val plaintext = try {
            GoClairveilCompat.asymDecrypt(
                ciphertext = cipherText,
                privateScalar = BigInteger(1, disclosureKey.toByteArray())
            )
        } catch (error: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Failed to decrypt disclosure payload", error)
        }
        return decodeDisclosurePayloadJson(plaintext)
    }

    public fun decryptDisclosurePayloadHex(cipherTextHex: String, disclosureKey: Bytes32): DisclosureV4Payload =
        decryptDisclosurePayload(decodeCanonicalHex(cipherTextHex, "disclosure ciphertext"), disclosureKey)

    public fun verifyDisclosurePayload(
        payload: DisclosureV4Payload,
        onChainDisclosureDigest: Bytes32? = null
    ): DisclosureVerificationReport {
        val (expectedDigest, assetDenomVerified) = computeExpectedDisclosureDigest(payload)
        val localDigest = payload.disclosureDigest ?: clairveilError(
            ClairveilErrorCode.INVALID_DISCLOSURE,
            "Disclosure payload is missing disclosure_digest_hex"
        )
        val localDigestMatch = localDigest == expectedDigest
        if (!localDigestMatch) {
            throw ClairveilException(
                ClairveilErrorCode.DISCLOSURE_DIGEST_MISMATCH,
                "Disclosure digest mismatch: payload has ${localDigest.toHex()}, expected ${expectedDigest.toHex()}"
            )
        }

        val onChainDigestUsed = onChainDisclosureDigest != null
        val onChainDigestMatch = onChainDisclosureDigest?.let { it == expectedDigest }
        if (onChainDigestUsed && onChainDigestMatch != true) {
            throw ClairveilException(
                ClairveilErrorCode.DISCLOSURE_DIGEST_MISMATCH,
                "On-chain disclosure digest mismatch: event has ${onChainDisclosureDigest!!.toHex()}, decoded payload resolves to ${expectedDigest.toHex()}"
            )
        }

        return DisclosureVerificationReport(
            verified = localDigestMatch && (!onChainDigestUsed || onChainDigestMatch == true),
            localDisclosureDigestMatch = localDigestMatch,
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

    public fun buildTransferPayload(
        inputs: List<SpendableNote>,
        outputNotes: List<ClairveilNote>,
        material: PrivacyMaterial,
        root: Bytes32,
        creator: String = "",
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
            val noteHash = GoClairveilCompat.mimcHash(
                spendable.note.amount.value,
                spendable.note.assetField,
                spendable.note.randomness
            )
            TransferInput(
                assetId = spendable.note.assetId,
                amount = spendable.note.amount,
                commitment = spendable.commitment,
                nullifier = spendable.nullifier ?: nullifier(spendable.note, material),
                merklePath = spendable.merklePath,
                note = spendable.note,
                noteHashSignature = GoClairveilCompat.signNoteHash(
                    messageHash = noteHash,
                    spendScalar = spendScalar,
                    spendPublicKey = EdwardsPoint(spendPublicKey.x, spendPublicKey.y)
                )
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
            targetPubKey = auditDisclosureTargetPubKey
        )
        val userDisclosure = buildUserDisclosure(
            fromNote = inputs.first().note,
            recipientOutput = outputs.first(),
            assetDenom = assetDenom,
            options = userDisclosureOptions
        )
        val selfViewDisclosure = buildSelfViewDisclosure(
            fromNote = inputs.first().note,
            recipientOutput = outputs.first(),
            assetDenom = assetDenom,
            targetPubKey = material.disclosurePublicKey?.compressed?.toByteArray()
                ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Privacy material is missing its disclosure public key")
        )
        return TransferPayload(
            creator = creator,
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
            preparedUserDisclosure = userDisclosure,
            preparedAuditDisclosure = auditDisclosure.takeIf { includeAuditDisclosure }
                ?: PreparedDisclosure(digest = Bytes32.from(ByteArray(Bytes32.SIZE))),
            preparedSelfViewDisclosure = selfViewDisclosure.takeIf { includeSelfViewDisclosure }
                ?: PreparedDisclosure(digest = null)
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
        val noteHash = GoClairveilCompat.mimcHash(
            input.note.amount.value,
            input.note.assetField,
            input.note.randomness,
            BigInteger(1, recipientBytes)
        )
        val transferInput = TransferInput(
            assetId = input.note.assetId,
            amount = input.note.amount,
            commitment = input.commitment,
            nullifier = input.nullifier ?: nullifier(input.note, material),
            merklePath = input.merklePath,
            note = input.note,
            noteHashSignature = GoClairveilCompat.signNoteHash(
                messageHash = noteHash,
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
        val fullCiphertext = encryptedNote.toByteArray()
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
        targetPubKey: ByteArray
    ): PreparedDisclosure {
        val recipientNote = recipientOutput.note
        val digest = Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
                    BigInteger.valueOf(255),
                    BigInteger.ZERO,
                    BigInteger(1, recipientOutput.commitment.toByteArray()),
                    recipientNote.amount.value,
                    recipientNote.assetField,
                    fromNote.receiverSpendPubKeyX,
                    fromNote.receiverSpendPubKeyY,
                    fromNote.receiverViewPubKeyX,
                    fromNote.receiverViewPubKeyY,
                    recipientNote.receiverSpendPubKeyX,
                    recipientNote.receiverSpendPubKeyY,
                    recipientNote.receiverViewPubKeyX,
                    recipientNote.receiverViewPubKeyY
                )
            )
        )
        val payloadJson = buildString {
            append('{')
            append("\"version\":\"v4\"")
            append(",\"plane\":\"audit\"")
            append(",\"policy\":7")
            append(",\"output_index\":0")
            append(",\"commitment_hex\":\"").append(recipientOutput.commitment.toHex()).append('"')
            append(",\"disclosure_digest_hex\":\"").append(digest.toHex()).append('"')
            append(",\"amount\":\"").append(recipientNote.amount.value).append('"')
            append(",\"asset_id_hex\":\"").append(GoClairveilCompat.canonicalHex(recipientNote.assetField)).append('"')
            append(",\"asset_denom\":\"").append(escapeJson(assetDenom)).append('"')
            append(",\"from_shielded_address\":\"").append(fromNote.recipient.encoded).append('"')
            append(",\"to_shielded_address\":\"").append(recipientNote.recipient.encoded).append('"')
            append('}')
        }.encodeToByteArray()
        return PreparedDisclosure(
            digest = digest,
            targetPubKey = targetPubKey,
            payload = GoClairveilCompat.asymEncrypt(payloadJson, GoClairveilCompat.decodePoint(targetPubKey))
        )
    }

    private fun buildUserDisclosure(
        fromNote: ClairveilNote,
        recipientOutput: TransferOutput,
        assetDenom: String,
        options: TransferDisclosureOptions
    ): PreparedDisclosure {
        if (options.policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            return PreparedDisclosure(digest = null)
        }

        val recipientNote = recipientOutput.note
        val digest = Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
                    BigInteger.valueOf(options.policy.wireValue.toLong()),
                    BigInteger.ZERO,
                    BigInteger(1, recipientOutput.commitment.toByteArray()),
                    if (options.policy.disclosesAmount) recipientNote.amount.value else BigInteger.ZERO,
                    if (options.policy.disclosesAmount) recipientNote.assetField else BigInteger.ZERO,
                    if (options.policy.disclosesFrom) fromNote.receiverSpendPubKeyX else BigInteger.ZERO,
                    if (options.policy.disclosesFrom) fromNote.receiverSpendPubKeyY else BigInteger.ZERO,
                    if (options.policy.disclosesFrom) fromNote.receiverViewPubKeyX else BigInteger.ZERO,
                    if (options.policy.disclosesFrom) fromNote.receiverViewPubKeyY else BigInteger.ZERO,
                    if (options.policy.disclosesTo) recipientNote.receiverSpendPubKeyX else BigInteger.ZERO,
                    if (options.policy.disclosesTo) recipientNote.receiverSpendPubKeyY else BigInteger.ZERO,
                    if (options.policy.disclosesTo) recipientNote.receiverViewPubKeyX else BigInteger.ZERO,
                    if (options.policy.disclosesTo) recipientNote.receiverViewPubKeyY else BigInteger.ZERO
                )
            )
        )
        val payloadJson = buildDisclosurePayloadJson(
            plane = "user",
            policy = options.policy.wireValue,
            recipientOutput = recipientOutput,
            disclosureDigest = digest,
            assetDenom = assetDenom,
            amount = recipientNote.amount.takeIf { options.policy.disclosesAmount },
            assetField = recipientNote.assetField.takeIf { options.policy.disclosesAmount },
            fromShieldedAddress = fromNote.recipient.encoded.takeIf { options.policy.disclosesFrom },
            toShieldedAddress = recipientNote.recipient.encoded.takeIf { options.policy.disclosesTo }
        )
        val payloadBytes = when (options.mode) {
            UserDisclosureMode.PUBLIC -> payloadJson
            UserDisclosureMode.RECIPIENT_ENCRYPTED -> GoClairveilCompat.asymEncrypt(
                payloadJson,
                GoClairveilCompat.decodePoint(options.targetPubKey)
            )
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
        targetPubKey: ByteArray
    ): PreparedDisclosure {
        val recipientNote = recipientOutput.note
        val digest = Bytes32.from(
            GoClairveilCompat.canonicalBytes(
                GoClairveilCompat.mimcHash(
                    BigInteger.valueOf(254),
                    BigInteger.ZERO,
                    BigInteger(1, recipientOutput.commitment.toByteArray()),
                    recipientNote.amount.value,
                    recipientNote.assetField,
                    fromNote.receiverSpendPubKeyX,
                    fromNote.receiverSpendPubKeyY,
                    fromNote.receiverViewPubKeyX,
                    fromNote.receiverViewPubKeyY,
                    recipientNote.receiverSpendPubKeyX,
                    recipientNote.receiverSpendPubKeyY,
                    recipientNote.receiverViewPubKeyX,
                    recipientNote.receiverViewPubKeyY
                )
            )
        )
        val payloadJson = buildDisclosurePayloadJson(
            plane = "self-view",
            policy = 7,
            recipientOutput = recipientOutput,
            disclosureDigest = digest,
            assetDenom = assetDenom,
            amount = recipientNote.amount,
            assetField = recipientNote.assetField,
            fromShieldedAddress = fromNote.recipient.encoded,
            toShieldedAddress = recipientNote.recipient.encoded
        )
        return PreparedDisclosure(
            digest = digest,
            payload = GoClairveilCompat.asymEncrypt(payloadJson, GoClairveilCompat.decodePoint(targetPubKey))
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

    private fun decodePublicDisclosure(
        preparedDisclosure: PreparedDisclosure,
        expectedPlane: DisclosurePlane,
        onChainDisclosureDigest: Bytes32?
    ): DecodedDisclosureV4 {
        clairveilRequire(preparedDisclosure.payload.isNotEmpty(), ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure payload must not be empty"
        }
        val payload = decodeDisclosurePayloadJson(preparedDisclosure.payload)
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
        val payload = decryptDisclosurePayload(preparedDisclosure.payload, disclosureKey)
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
                GoClairveilCompat.mimcHash(
                    BigInteger.valueOf(255),
                    outputIndex,
                    commitment,
                    amount,
                    assetId,
                    spendPubKeyX(from),
                    spendPubKeyY(from),
                    viewPubKeyX(from),
                    viewPubKeyY(from),
                    spendPubKeyX(to),
                    spendPubKeyY(to),
                    viewPubKeyX(to),
                    viewPubKeyY(to)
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
                GoClairveilCompat.mimcHash(
                    BigInteger.valueOf(254),
                    outputIndex,
                    commitment,
                    amount,
                    assetId,
                    spendPubKeyX(from),
                    spendPubKeyY(from),
                    viewPubKeyX(from),
                    viewPubKeyY(from),
                    spendPubKeyX(to),
                    spendPubKeyY(to),
                    viewPubKeyX(to),
                    viewPubKeyY(to)
                )
            }

            DisclosurePlane.USER -> {
                val policy = TransferDisclosurePolicy.fromWireValue(payload.policy)
                GoClairveilCompat.mimcHash(
                    BigInteger.valueOf(policy.wireValue.toLong()),
                    outputIndex,
                    commitment,
                    if (policy.disclosesAmount) {
                        amountAsset.amount?.value ?: clairveilError(
                            ClairveilErrorCode.INVALID_DISCLOSURE,
                            "Amount disclosure requires amount and asset fields"
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesAmount) {
                        amountAsset.assetId ?: clairveilError(
                            ClairveilErrorCode.INVALID_DISCLOSURE,
                            "Amount disclosure requires amount and asset fields"
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesFrom) {
                        spendPubKeyX(
                            fromAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "From disclosure requires the full sender shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesFrom) {
                        spendPubKeyY(
                            fromAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "From disclosure requires the full sender shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesFrom) {
                        viewPubKeyX(
                            fromAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "From disclosure requires the full sender shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesFrom) {
                        viewPubKeyY(
                            fromAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "From disclosure requires the full sender shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesTo) {
                        spendPubKeyX(
                            toAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "To disclosure requires the full recipient shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesTo) {
                        spendPubKeyY(
                            toAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "To disclosure requires the full recipient shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesTo) {
                        viewPubKeyX(
                            toAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "To disclosure requires the full recipient shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    },
                    if (policy.disclosesTo) {
                        viewPubKeyY(
                            toAddress ?: clairveilError(
                                ClairveilErrorCode.INVALID_DISCLOSURE,
                                "To disclosure requires the full recipient shielded address"
                            )
                        )
                    } else {
                        BigInteger.ZERO
                    }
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
        if (amount == null || assetId == null || assetDenom.isNullOrBlank()) {
            clairveilError(
                ClairveilErrorCode.INVALID_DISCLOSURE,
                "Amount disclosure payload must include amount, asset_id_hex, and asset_denom together"
            )
        }
        val expectedAssetId = GoClairveilCompat.hashString(assetDenom)
        val actualAssetId = BigInteger(1, assetId.toByteArray())
        clairveilRequire(actualAssetId == expectedAssetId, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Asset denom \"$assetDenom\" does not match asset_id_hex ${assetId.toHex()}"
        }
        return DecodedDisclosureAmountAsset(
            amount = amount,
            assetId = actualAssetId,
            assetDenomVerified = true
        )
    }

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
