package io.clairveil.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger

public data class NoteSource(
    public val height: Long? = null,
    public val txHash: String? = null
)

public data class ClairveilNote(
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val recipient: ShieldedAddress,
    public val rho: Bytes32,
    public val blinding: Bytes32,
    public val memo: String? = null,
    public val source: NoteSource? = null,
    public val receiverSpendPubKeyX: BigInteger =
        recipient.spendPublicKey?.x ?: BigInteger.ZERO,
    public val receiverSpendPubKeyY: BigInteger =
        recipient.spendPublicKey?.y ?: BigInteger.ZERO,
    public val receiverViewPubKeyX: BigInteger =
        recipient.viewPublicKey?.x ?: BigInteger.ZERO,
    public val receiverViewPubKeyY: BigInteger =
        recipient.viewPublicKey?.y ?: BigInteger.ZERO,
    public val assetField: BigInteger = GoClairveilCompat.assetIdField(assetId.value),
    public val randomness: BigInteger = BigInteger(1, rho.toByteArray()).mod(GoClairveilCompat.fieldModulus)
) {
    init {
        clairveilRequire(memo == null || memo.encodeToByteArray().size <= 1024, ClairveilErrorCode.INVALID_NOTE) {
            "Note memo must be 1024 bytes or smaller"
        }
    }
}

public fun ClairveilNote.matchesAssetId(assetId: AssetId): Boolean =
    this.assetId == assetId || assetField == GoClairveilCompat.assetIdField(assetId.value)

public fun ClairveilNote.withResolvedAssetId(assetId: AssetId): ClairveilNote =
    if (matchesAssetId(assetId) && this.assetId != assetId) {
        copy(assetId = assetId)
    } else {
        this
    }

public data class EncryptedNote(
    public val version: String,
    public val recipientKey: Bytes32,
    public val keySalt: Bytes32,
    public val nonce: ByteArray,
    public val ciphertext: ByteArray,
    public val ephemeralPublicKey: Bytes32? = null
) {
    init {
        clairveilRequire(version == ClairveilProtocol.NOTE_VERSION, ClairveilErrorCode.INVALID_NOTE) {
            "Unsupported encrypted note version $version"
        }
        clairveilRequire(nonce.size == NONCE_SIZE, ClairveilErrorCode.INVALID_NOTE) {
            "Encrypted note nonce must be $NONCE_SIZE bytes"
        }
    }

    public fun toByteArray(): ByteArray = ClairveilNoteCodec.encodeEncrypted(this)

    public companion object {
        public const val NONCE_SIZE: Int = 12

        public fun fromBytes(bytes: ByteArray): EncryptedNote = ClairveilNoteCodec.decodeEncrypted(bytes)

        public fun fromEciesBytes(bytes: ByteArray): EncryptedNote = ClairveilNoteCodec.decodeEciesEncrypted(bytes)
    }
}

public object ClairveilNoteCodec {
    private const val NOTE_MAGIC = 0x43564e31
    private const val ENCRYPTED_MAGIC = 0x43564531

    public fun encode(note: ClairveilNote): ByteArray {
        return FixedPayloadV1.encodeNotePlaintextV1(note)
    }

    private fun encodeLegacy(note: ClairveilNote): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeInt(NOTE_MAGIC)
            data.writeUTF(note.assetId.value)
            data.writeUTF(note.amount.value.toString())
            data.writeUTF(note.recipient.encoded)
            data.write(note.rho.toByteArray())
            data.write(note.blinding.toByteArray())
            data.writeBoolean(note.memo != null)
            if (note.memo != null) data.writeUTF(note.memo)
            data.writeBoolean(note.source != null)
            if (note.source != null) {
                data.writeBoolean(note.source.height != null)
                if (note.source.height != null) data.writeLong(note.source.height)
                data.writeBoolean(note.source.txHash != null)
                if (note.source.txHash != null) data.writeUTF(note.source.txHash)
            }
        }
        return out.toByteArray()
    }

    public fun decode(bytes: ByteArray): ClairveilNote {
        if (FixedPayloadV1.isNotePlaintextV1(bytes)) {
            return FixedPayloadV1.decodeNotePlaintextV1(bytes)
        }
        if (bytes.firstOrNull()?.toInt()?.toChar() == '{') {
            val note = GoClairveilCompat.noteFromJson(bytes)
            val spendPoint = EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)
            val viewPoint = EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)
            val address = ShieldedAddressCodec.encode(
                prefix = "clairs",
                spendPublicKey = spendPoint,
                viewPublicKey = viewPoint,
                depositEncryptionSeed = null
            )
            return ClairveilNote(
                assetId = AssetId(GoClairveilCompat.denomFromAssetField(note.assetId)),
                amount = BaseUnits(note.amount),
                recipient = address,
                rho = Bytes32.from(GoClairveilCompat.canonicalBytes(note.randomness)),
                blinding = Bytes32.from(ByteArray(Bytes32.SIZE)),
                memo = note.memo.ifEmpty { null },
                receiverSpendPubKeyX = note.receiverSpendPubKeyX,
                receiverSpendPubKeyY = note.receiverSpendPubKeyY,
                receiverViewPubKeyX = note.receiverViewPubKeyX,
                receiverViewPubKeyY = note.receiverViewPubKeyY,
                assetField = note.assetId,
                randomness = note.randomness
            )
        }
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { data ->
                clairveilRequire(data.readInt() == NOTE_MAGIC, ClairveilErrorCode.INVALID_NOTE) {
                    "Invalid note encoding"
                }
                val assetId = AssetId(data.readUTF())
                val amount = BaseUnits(BigInteger(data.readUTF()))
                val recipient = ShieldedAddressCodec.decode(data.readUTF())
                val rho = ByteArray(Bytes32.SIZE).also(data::readFully)
                val blinding = ByteArray(Bytes32.SIZE).also(data::readFully)
                val memo = if (data.readBoolean()) data.readUTF() else null
                val source = if (data.readBoolean()) {
                    val height = if (data.readBoolean()) data.readLong() else null
                    val txHash = if (data.readBoolean()) data.readUTF() else null
                    NoteSource(height = height, txHash = txHash)
                } else {
                    null
                }
                ClairveilNote(
                    assetId = assetId,
                    amount = amount,
                    recipient = recipient,
                    rho = Bytes32.from(rho),
                    blinding = Bytes32.from(blinding),
                    memo = memo,
                    source = source
                )
            }
        } catch (e: ClairveilException) {
            throw e
        } catch (e: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_NOTE, "Malformed note encoding", e)
        }
    }

    public fun encodeEncrypted(note: EncryptedNote): ByteArray {
        val raw = note.ephemeralPublicKey?.toByteArray()?.let { it + note.nonce + note.ciphertext }
            ?: (note.nonce + note.ciphertext)
        val kind = if (note.ephemeralPublicKey == null) {
            EncryptedEnvelopeKindV1.DEPOSIT_NOTE
        } else {
            EncryptedEnvelopeKindV1.TRANSFER_NOTE
        }
        if (raw.size != kind.ciphertextSize) {
            return encodeEncryptedLegacy(note)
        }
        return FixedPayloadV1.wrapEncryptedEnvelope(kind, raw)
    }

    private fun encodeEncryptedLegacy(note: EncryptedNote): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeInt(ENCRYPTED_MAGIC)
            data.writeUTF(note.version)
            data.write(note.recipientKey.toByteArray())
            data.write(note.keySalt.toByteArray())
            data.writeInt(note.nonce.size)
            data.write(note.nonce)
            data.writeInt(note.ciphertext.size)
            data.write(note.ciphertext)
        }
        return out.toByteArray()
    }

    public fun decodeEncrypted(bytes: ByteArray): EncryptedNote {
        val unwrapped = FixedPayloadV1.tryUnwrapEncryptedEnvelope(bytes, EncryptedEnvelopeKindV1.DEPOSIT_NOTE)
        if (unwrapped != null) {
            return decodeRawDepositEncrypted(unwrapped)
        }
        if (bytes.size > EncryptedNote.NONCE_SIZE + 16 && !bytes.copyOfRange(0, 4).contentEquals(intMagic(ENCRYPTED_MAGIC))) {
            return decodeRawDepositEncrypted(bytes)
        }
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { data ->
                clairveilRequire(data.readInt() == ENCRYPTED_MAGIC, ClairveilErrorCode.INVALID_NOTE) {
                    "Invalid encrypted note encoding"
                }
                val version = data.readUTF()
                val recipientKey = ByteArray(Bytes32.SIZE).also(data::readFully)
                val keySalt = ByteArray(Bytes32.SIZE).also(data::readFully)
                val nonceSize = data.readInt()
                clairveilRequire(nonceSize in 1..64, ClairveilErrorCode.INVALID_NOTE) {
                    "Invalid encrypted note nonce size"
                }
                val nonce = ByteArray(nonceSize).also(data::readFully)
                val ciphertextSize = data.readInt()
                clairveilRequire(ciphertextSize in 1..(1024 * 1024), ClairveilErrorCode.INVALID_NOTE) {
                    "Invalid encrypted note ciphertext size"
                }
                val ciphertext = ByteArray(ciphertextSize).also(data::readFully)
                EncryptedNote(
                    version = version,
                    recipientKey = Bytes32.from(recipientKey),
                    keySalt = Bytes32.from(keySalt),
                    nonce = nonce,
                    ciphertext = ciphertext
                )
            }
        } catch (e: ClairveilException) {
            throw e
        } catch (e: Exception) {
            clairveilError(ClairveilErrorCode.INVALID_NOTE, "Malformed encrypted note encoding", e)
        }
    }

    public fun decodeEciesEncrypted(bytes: ByteArray): EncryptedNote {
        val raw = FixedPayloadV1.tryUnwrapEncryptedEnvelope(bytes, EncryptedEnvelopeKindV1.TRANSFER_NOTE) ?: bytes
        clairveilRequire(raw.size > Bytes32.SIZE + EncryptedNote.NONCE_SIZE + 16, ClairveilErrorCode.INVALID_NOTE) {
            "Invalid ECIES encrypted note length"
        }
        return decodeRawEciesEncrypted(raw)
    }

    internal fun encodeRawEncrypted(note: EncryptedNote): ByteArray =
        note.ephemeralPublicKey?.toByteArray()?.let { it + note.nonce + note.ciphertext }
            ?: (note.nonce + note.ciphertext)

    private fun decodeRawDepositEncrypted(bytes: ByteArray): EncryptedNote =
        EncryptedNote(
            version = ClairveilProtocol.NOTE_VERSION,
            recipientKey = Bytes32.from(ByteArray(Bytes32.SIZE)),
            keySalt = Bytes32.from(ByteArray(Bytes32.SIZE)),
            nonce = bytes.copyOfRange(0, EncryptedNote.NONCE_SIZE),
            ciphertext = bytes.copyOfRange(EncryptedNote.NONCE_SIZE, bytes.size)
        )

    private fun decodeRawEciesEncrypted(bytes: ByteArray): EncryptedNote {
        clairveilRequire(bytes.size > Bytes32.SIZE + EncryptedNote.NONCE_SIZE + 16, ClairveilErrorCode.INVALID_NOTE) {
            "Invalid ECIES encrypted note length"
        }
        return EncryptedNote(
            version = ClairveilProtocol.NOTE_VERSION,
            recipientKey = Bytes32.from(ByteArray(Bytes32.SIZE)),
            keySalt = Bytes32.from(ByteArray(Bytes32.SIZE)),
            ephemeralPublicKey = Bytes32.from(bytes.copyOfRange(0, Bytes32.SIZE)),
            nonce = bytes.copyOfRange(Bytes32.SIZE, Bytes32.SIZE + EncryptedNote.NONCE_SIZE),
            ciphertext = bytes.copyOfRange(Bytes32.SIZE + EncryptedNote.NONCE_SIZE, bytes.size)
        )
    }

    private fun intMagic(value: Int): ByteArray =
        byteArrayOf(
            (value ushr 24).toByte(),
            (value ushr 16).toByte(),
            (value ushr 8).toByte(),
            value.toByte()
        )
}
