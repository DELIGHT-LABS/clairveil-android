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
