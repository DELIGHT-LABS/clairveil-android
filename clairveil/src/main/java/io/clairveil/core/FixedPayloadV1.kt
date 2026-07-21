package io.clairveil.core

import java.math.BigInteger

internal enum class EncryptedEnvelopeKindV1(val wireValue: Int, val ciphertextSize: Int) {
    DEPOSIT_NOTE(1, NOTE_PLAINTEXT_V1_SIZE + SYMMETRIC_ENVELOPE_OVERHEAD_V1),
    TRANSFER_NOTE(2, NOTE_PLAINTEXT_V1_SIZE + ECIES_ENVELOPE_OVERHEAD_V1),
    USER_DISCLOSURE(3, DISCLOSURE_PLAINTEXT_V1_SIZE + ECIES_ENVELOPE_OVERHEAD_V1),
    AUDIT_DISCLOSURE(4, DISCLOSURE_PLAINTEXT_V1_SIZE + ECIES_ENVELOPE_OVERHEAD_V1),
    SELF_VIEW_DISCLOSURE(5, DISCLOSURE_PLAINTEXT_V1_SIZE + ECIES_ENVELOPE_OVERHEAD_V1);

    companion object {
        fun fromWireValue(value: Int): EncryptedEnvelopeKindV1 =
            entries.firstOrNull { it.wireValue == value }
                ?: clairveilError(ClairveilErrorCode.INVALID_PAYLOAD, "Unsupported encrypted envelope kind $value")
    }
}

internal object FixedPayloadV1 {
    private const val FIXED_BINARY_VERSION_V1 = 1
    private const val ENCRYPTED_ENVELOPE_HEADER_SIZE = 20
    private const val NOTE_MEMO_CAPACITY_V1 = 128
    private val encryptedEnvelopeDomainTag = fixedDomainTag("clairveil.encrypted-envelope.v1")
    private val notePlaintextDomainTag = fixedDomainTag("clairveil.note-plaintext.v1")
    private val disclosurePlaintextDomainTag = fixedDomainTag("clairveil.disclosure-plaintext.v1")

    fun wrapEncryptedEnvelope(
        kind: EncryptedEnvelopeKindV1,
        cipherText: ByteArray
    ): ByteArray {
        clairveilRequire(cipherText.size == kind.ciphertextSize, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Encrypted envelope kind ${kind.wireValue} ciphertext must be exactly ${kind.ciphertextSize} bytes, got ${cipherText.size}"
        }
        val encoded = ByteArray(ENCRYPTED_ENVELOPE_HEADER_SIZE + cipherText.size)
        var offset = 0
        offset = encoded.putBytes(offset, encryptedEnvelopeDomainTag)
        offset = encoded.putUInt16(offset, FIXED_BINARY_VERSION_V1)
        encoded[offset++] = kind.wireValue.toByte()
        encoded[offset++] = 0
        encoded.putBytes(offset, cipherText)
        return encoded
    }

    fun unwrapEncryptedEnvelope(
        encoded: ByteArray,
        expectedKind: EncryptedEnvelopeKindV1
    ): ByteArray {
        clairveilRequire(
            encoded.size == ENCRYPTED_ENVELOPE_HEADER_SIZE + expectedKind.ciphertextSize,
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Encrypted envelope kind ${expectedKind.wireValue} must be exactly " +
                "${ENCRYPTED_ENVELOPE_HEADER_SIZE + expectedKind.ciphertextSize} bytes, got ${encoded.size}"
        }
        clairveilRequire(
            encoded.copyOfRange(0, encryptedEnvelopeDomainTag.size).contentEquals(encryptedEnvelopeDomainTag),
            ClairveilErrorCode.INVALID_PAYLOAD
        ) {
            "Invalid encrypted envelope domain tag"
        }
        clairveilRequire(encoded.readUInt16(16) == FIXED_BINARY_VERSION_V1, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported encrypted envelope version ${encoded.readUInt16(16)}"
        }
        val kind = EncryptedEnvelopeKindV1.fromWireValue(encoded[18].toInt() and 0xff)
        clairveilRequire(kind == expectedKind, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Encrypted envelope kind mismatch: got ${kind.wireValue}, expected ${expectedKind.wireValue}"
        }
        clairveilRequire(encoded[19].toInt() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Encrypted envelope reserved byte must be zero"
        }
        return encoded.copyOfRange(ENCRYPTED_ENVELOPE_HEADER_SIZE, encoded.size)
    }

    fun tryUnwrapEncryptedEnvelope(
        encoded: ByteArray,
        expectedKind: EncryptedEnvelopeKindV1
    ): ByteArray? =
        runCatching { unwrapEncryptedEnvelope(encoded, expectedKind) }.getOrNull()

    fun isNotePlaintextV1(encoded: ByteArray): Boolean =
        encoded.size == NOTE_PLAINTEXT_V1_SIZE &&
            encoded.copyOfRange(0, notePlaintextDomainTag.size).contentEquals(notePlaintextDomainTag)

    fun encodeNotePlaintextV1(note: ClairveilNote): ByteArray {
        val memo = note.memo.orEmpty().encodeToByteArray()
        clairveilRequire(memo.size <= NOTE_MEMO_CAPACITY_V1, ClairveilErrorCode.INVALID_NOTE) {
            "NotePlaintextV1 memo must be $NOTE_MEMO_CAPACITY_V1 bytes or smaller"
        }
        val encoded = ByteArray(NOTE_PLAINTEXT_V1_SIZE)
        var offset = 0
        offset = encoded.putBytes(offset, notePlaintextDomainTag)
        offset = encoded.putUInt16(offset, FIXED_BINARY_VERSION_V1)
        offset += 2
        listOf(
            note.receiverSpendPubKeyX,
            note.receiverSpendPubKeyY,
            note.receiverViewPubKeyX,
            note.receiverViewPubKeyY
        ).forEach { field ->
            offset = encoded.putField(offset, field)
        }
        offset = encoded.putUInt64(offset, note.amount.value)
        offset = encoded.putField(offset, note.assetField)
        offset = encoded.putField(offset, note.randomness)
        offset = encoded.putUInt16(offset, memo.size)
        offset = encoded.putBytes(offset, memo)
        offset += NOTE_MEMO_CAPACITY_V1 - memo.size
        clairveilRequire(offset == encoded.size, ClairveilErrorCode.INVALID_NOTE) {
            "Internal NotePlaintextV1 size mismatch: wrote $offset, expected ${encoded.size}"
        }
        return encoded
    }

    fun decodeNotePlaintextV1(encoded: ByteArray): ClairveilNote {
        clairveilRequire(encoded.size == NOTE_PLAINTEXT_V1_SIZE, ClairveilErrorCode.INVALID_NOTE) {
            "NotePlaintextV1 must be exactly $NOTE_PLAINTEXT_V1_SIZE bytes, got ${encoded.size}"
        }
        var offset = 0
        clairveilRequire(
            encoded.copyOfRange(offset, offset + notePlaintextDomainTag.size).contentEquals(notePlaintextDomainTag),
            ClairveilErrorCode.INVALID_NOTE
        ) {
            "Invalid NotePlaintextV1 domain tag"
        }
        offset += notePlaintextDomainTag.size
        clairveilRequire(encoded.readUInt16(offset) == FIXED_BINARY_VERSION_V1, ClairveilErrorCode.INVALID_NOTE) {
            "Unsupported NotePlaintextV1 version ${encoded.readUInt16(offset)}"
        }
        offset += 2
        clairveilRequire(encoded[offset].toInt() == 0 && encoded[offset + 1].toInt() == 0, ClairveilErrorCode.INVALID_NOTE) {
            "NotePlaintextV1 reserved flags must be zero"
        }
        offset += 2

        val spendX = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val spendY = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val viewX = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val viewY = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val amount = BigInteger(1, encoded.copyOfRange(offset, offset + 8))
        offset += 8
        val assetId = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val randomness = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val memoLength = encoded.readUInt16(offset)
        offset += 2
        clairveilRequire(memoLength <= NOTE_MEMO_CAPACITY_V1, ClairveilErrorCode.INVALID_NOTE) {
            "NotePlaintextV1 memo length $memoLength exceeds capacity"
        }
        val memoRegion = encoded.copyOfRange(offset, offset + NOTE_MEMO_CAPACITY_V1)
        clairveilRequire(memoRegion.copyOfRange(memoLength, memoRegion.size).all { it.toInt() == 0 }, ClairveilErrorCode.INVALID_NOTE) {
            "NotePlaintextV1 memo padding must be zero"
        }
        val memo = memoRegion.copyOfRange(0, memoLength).decodeToString()
        offset += NOTE_MEMO_CAPACITY_V1
        clairveilRequire(offset == encoded.size, ClairveilErrorCode.INVALID_NOTE) {
            "NotePlaintextV1 trailing bytes are not allowed"
        }

        val spendPoint = EdwardsPoint(spendX, spendY)
        val viewPoint = EdwardsPoint(viewX, viewY)
        val address = ShieldedAddressCodec.encode(
            prefix = "clairs",
            spendPublicKey = spendPoint,
            viewPublicKey = viewPoint,
            depositEncryptionSeed = null
        )
        return ClairveilNote(
            assetId = AssetId(GoClairveilCompat.denomFromAssetField(assetId)),
            amount = BaseUnits(amount),
            recipient = address,
            rho = Bytes32.from(GoClairveilCompat.canonicalBytes(randomness)),
            blinding = Bytes32.from(ByteArray(Bytes32.SIZE)),
            memo = memo.ifEmpty { null },
            receiverSpendPubKeyX = spendX,
            receiverSpendPubKeyY = spendY,
            receiverViewPubKeyX = viewX,
            receiverViewPubKeyY = viewY,
            assetField = assetId,
            randomness = randomness
        )
    }

    fun isDisclosurePlaintextV1(encoded: ByteArray): Boolean =
        encoded.size == DISCLOSURE_PLAINTEXT_V1_SIZE &&
            encoded.copyOfRange(0, disclosurePlaintextDomainTag.size).contentEquals(disclosurePlaintextDomainTag)

    fun encodeDisclosurePlaintextV1(payload: DisclosurePlaintextV1): ByteArray {
        val encoded = ByteArray(DISCLOSURE_PLAINTEXT_V1_SIZE)
        var offset = 0
        offset = encoded.putBytes(offset, disclosurePlaintextDomainTag)
        offset = encoded.putUInt16(offset, FIXED_BINARY_VERSION_V1)
        encoded[offset++] = payload.plane.wireValue.toByte()
        encoded[offset++] = 0
        offset = encoded.putUInt32(offset, payload.outputIndex.toLong())
        offset = encoded.putUInt32(offset, payload.policy)
        offset = encoded.putUInt32(offset, payload.disclosedFieldBitmap)
        offset = encoded.putField(offset, payload.commitment)
        offset = encoded.putUInt64(offset, payload.amount)
        listOf(
            payload.assetId,
            payload.senderSpendKeyX,
            payload.senderSpendKeyY,
            payload.senderViewKeyX,
            payload.senderViewKeyY,
            payload.recipientSpendKeyX,
            payload.recipientSpendKeyY,
            payload.recipientViewKeyX,
            payload.recipientViewKeyY,
            payload.disclosureBlinding
        ).forEach { field ->
            offset = encoded.putField(offset, field)
        }
        clairveilRequire(offset == encoded.size, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Internal DisclosurePlaintextV1 size mismatch: wrote $offset, expected ${encoded.size}"
        }
        return encoded
    }

    fun decodeDisclosurePlaintextV1(encoded: ByteArray): DisclosurePlaintextV1 {
        clairveilRequire(encoded.size == DISCLOSURE_PLAINTEXT_V1_SIZE, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "DisclosurePlaintextV1 must be exactly $DISCLOSURE_PLAINTEXT_V1_SIZE bytes, got ${encoded.size}"
        }
        var offset = 0
        clairveilRequire(
            encoded.copyOfRange(offset, offset + disclosurePlaintextDomainTag.size).contentEquals(disclosurePlaintextDomainTag),
            ClairveilErrorCode.INVALID_DISCLOSURE
        ) {
            "Invalid DisclosurePlaintextV1 domain tag"
        }
        offset += disclosurePlaintextDomainTag.size
        clairveilRequire(encoded.readUInt16(offset) == FIXED_BINARY_VERSION_V1, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Unsupported DisclosurePlaintextV1 version ${encoded.readUInt16(offset)}"
        }
        offset += 2
        val plane = DisclosurePlaintextPlane.fromWireValue(encoded[offset].toInt() and 0xff)
        offset++
        clairveilRequire(encoded[offset].toInt() == 0, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "DisclosurePlaintextV1 reserved byte must be zero"
        }
        offset++
        val outputIndex = encoded.readUInt32(offset).also { offset += 4 }
        val policy = encoded.readUInt32(offset).also { offset += 4 }
        val disclosedFieldBitmap = encoded.readUInt32(offset).also { offset += 4 }
        val commitment = encoded.readField(offset).also { offset += Bytes32.SIZE }
        val amount = BigInteger(1, encoded.copyOfRange(offset, offset + 8)).also { offset += 8 }
        val fields = List(10) {
            encoded.readField(offset).also { offset += Bytes32.SIZE }
        }
        clairveilRequire(offset == encoded.size, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "DisclosurePlaintextV1 trailing bytes are not allowed"
        }
        return DisclosurePlaintextV1(
            plane = plane,
            outputIndex = outputIndex.toInt(),
            policy = policy,
            disclosedFieldBitmap = disclosedFieldBitmap,
            commitment = commitment,
            amount = amount,
            assetId = fields[0],
            senderSpendKeyX = fields[1],
            senderSpendKeyY = fields[2],
            senderViewKeyX = fields[3],
            senderViewKeyY = fields[4],
            recipientSpendKeyX = fields[5],
            recipientSpendKeyY = fields[6],
            recipientViewKeyX = fields[7],
            recipientViewKeyY = fields[8],
            disclosureBlinding = fields[9]
        )
    }

    private fun fixedDomainTag(label: String): ByteArray =
        CryptoPrimitives.sha256(label.encodeToByteArray()).copyOfRange(0, 16)

    private fun ByteArray.readUInt16(offset: Int): Int =
        ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

    private fun ByteArray.readUInt32(offset: Int): Long =
        ((this[offset].toLong() and 0xff) shl 24) or
            ((this[offset + 1].toLong() and 0xff) shl 16) or
            ((this[offset + 2].toLong() and 0xff) shl 8) or
            (this[offset + 3].toLong() and 0xff)

    private fun ByteArray.readField(offset: Int): BigInteger =
        BigInteger(1, copyOfRange(offset, offset + Bytes32.SIZE))

    private fun ByteArray.putBytes(offset: Int, bytes: ByteArray): Int {
        bytes.copyInto(this, destinationOffset = offset)
        return offset + bytes.size
    }

    private fun ByteArray.putUInt16(offset: Int, value: Int): Int {
        clairveilRequire(value in 0..0xffff, ClairveilErrorCode.INVALID_PAYLOAD) {
            "uint16 value out of range: $value"
        }
        this[offset] = (value ushr 8).toByte()
        this[offset + 1] = value.toByte()
        return offset + 2
    }

    private fun ByteArray.putUInt32(offset: Int, value: Long): Int {
        clairveilRequire(value in 0..0xffff_ffffL, ClairveilErrorCode.INVALID_PAYLOAD) {
            "uint32 value out of range: $value"
        }
        this[offset] = (value ushr 24).toByte()
        this[offset + 1] = (value ushr 16).toByte()
        this[offset + 2] = (value ushr 8).toByte()
        this[offset + 3] = value.toByte()
        return offset + 4
    }

    private fun ByteArray.putUInt64(offset: Int, value: BigInteger): Int {
        clairveilRequire(value.signum() >= 0 && value.bitLength() <= 64, ClairveilErrorCode.INVALID_AMOUNT) {
            "uint64 value out of range: $value"
        }
        val raw = value.toByteArray()
        val trimmed = raw.dropWhile { it.toInt() == 0 }.toByteArray()
        clairveilRequire(trimmed.size <= 8, ClairveilErrorCode.INVALID_AMOUNT) {
            "uint64 value out of range: $value"
        }
        trimmed.copyInto(this, destinationOffset = offset + 8 - trimmed.size)
        return offset + 8
    }

    private fun ByteArray.putField(offset: Int, value: BigInteger): Int {
        clairveilRequire(value.signum() >= 0 && value < GoClairveilCompat.fieldModulus, ClairveilErrorCode.INVALID_PAYLOAD) {
            "field element is outside the BN254 scalar field"
        }
        value.toFixed32().copyInto(this, destinationOffset = offset)
        return offset + Bytes32.SIZE
    }

    private fun BigInteger.toFixed32(): ByteArray {
        val raw = toByteArray()
        val trimmed = raw.dropWhile { it.toInt() == 0 }.toByteArray()
        clairveilRequire(trimmed.size <= Bytes32.SIZE, ClairveilErrorCode.INVALID_BYTES) {
            "field element exceeds ${Bytes32.SIZE} bytes"
        }
        return ByteArray(Bytes32.SIZE).also {
            trimmed.copyInto(it, destinationOffset = Bytes32.SIZE - trimmed.size)
        }
    }
}

private const val NOTE_PLAINTEXT_V1_SIZE = 350
private const val DISCLOSURE_PLAINTEXT_V1_SIZE = 392
private const val SYMMETRIC_ENVELOPE_OVERHEAD_V1 = 28
private const val ECIES_ENVELOPE_OVERHEAD_V1 = 60

internal enum class DisclosurePlaintextPlane(val wireValue: Int) {
    USER(1),
    FULL(2);

    companion object {
        fun fromWireValue(value: Int): DisclosurePlaintextPlane =
            entries.firstOrNull { it.wireValue == value }
                ?: clairveilError(ClairveilErrorCode.INVALID_DISCLOSURE, "Unsupported DisclosurePlaintextV1 plane $value")
    }
}

internal data class DisclosurePlaintextV1(
    val plane: DisclosurePlaintextPlane,
    val outputIndex: Int,
    val policy: Long,
    val disclosedFieldBitmap: Long,
    val commitment: BigInteger,
    val amount: BigInteger,
    val assetId: BigInteger,
    val senderSpendKeyX: BigInteger,
    val senderSpendKeyY: BigInteger,
    val senderViewKeyX: BigInteger,
    val senderViewKeyY: BigInteger,
    val recipientSpendKeyX: BigInteger,
    val recipientSpendKeyY: BigInteger,
    val recipientViewKeyX: BigInteger,
    val recipientViewKeyY: BigInteger,
    val disclosureBlinding: BigInteger
)
