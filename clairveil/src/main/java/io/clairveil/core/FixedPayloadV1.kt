package io.clairveil.core

import java.math.BigInteger

internal enum class EncryptedEnvelopeKindV1(val wireValue: Int, val ciphertextSize: Int) {
    DEPOSIT_NOTE(1, NOTE_PLAINTEXT_V1_SIZE + SYMMETRIC_ENVELOPE_OVERHEAD_V1),
    TRANSFER_NOTE(2, NOTE_PLAINTEXT_V1_SIZE + ECIES_ENVELOPE_OVERHEAD_V1);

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

    fun isNotePlaintextV1(encoded: ByteArray): Boolean =
        encoded.size == NOTE_PLAINTEXT_V1_SIZE &&
            encoded.copyOfRange(0, notePlaintextDomainTag.size).contentEquals(notePlaintextDomainTag)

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

    private fun fixedDomainTag(label: String): ByteArray =
        CryptoPrimitives.sha256(label.encodeToByteArray()).copyOfRange(0, 16)

    private fun ByteArray.readUInt16(offset: Int): Int =
        ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

    private fun ByteArray.readField(offset: Int): BigInteger =
        BigInteger(1, copyOfRange(offset, offset + Bytes32.SIZE))
}

private const val NOTE_PLAINTEXT_V1_SIZE = 350
private const val SYMMETRIC_ENVELOPE_OVERHEAD_V1 = 28
private const val ECIES_ENVELOPE_OVERHEAD_V1 = 60
