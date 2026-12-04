package io.clairveil.core.note.v2

import io.clairveil.core.account.ShieldedAddressCodec
import io.clairveil.core.amount.Amount128
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.types.Bytes32
import java.nio.ByteBuffer

/** Strict privacy-fixed-v2 codec. Never probes or falls back to a V1/JSON decoder. */
public object V2NoteCodec {
    public const val PLAINTEXT_SIZE: Int = 358
    public const val MEMO_CAPACITY: Int = 128
    private val domain = V2Encoding.tag("clairveil.note-plaintext.v2")

    public fun encode(note: ClairveilNote): ByteArray {
        validate(note)
        val memo = V2Encoding.utf8(note.memo.orEmpty())
        return ByteBuffer.allocate(PLAINTEXT_SIZE).apply {
            put(domain)
            putShort(2)
            putShort(0)
            for (value in listOf(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY, note.receiverViewPubKeyX, note.receiverViewPubKeyY)) put(V2Encoding.field(value))
            put(Amount128.fromBaseUnits(note.amount).toBytes16())
            put(V2Encoding.field(note.assetField))
            put(V2Encoding.field(note.randomness))
            putShort(memo.size.toShort())
            put(memo)
            put(ByteArray(MEMO_CAPACITY - memo.size))
        }.array()
    }

    public fun decode(bytes: ByteArray, assetId: AssetId? = null, shieldedPrefix: String = "clairs"): ClairveilNote {
        require(bytes.size == PLAINTEXT_SIZE) { "V2 note must be exactly 358 bytes" }
        val buffer = ByteBuffer.wrap(bytes)
        fun bytes(size: Int): ByteArray = ByteArray(size).also { buffer.get(it) }
        require(bytes(16).contentEquals(domain)) { "Invalid V2 note domain" }
        require(buffer.short.toInt() == 2 && buffer.short.toInt() == 0) { "Invalid V2 note version or reserved flags" }
        val keys = List(4) { V2Encoding.field(bytes(32)) }
        val amount = Amount128.fromBytes16(bytes(16)).toBaseUnits()
        val asset = V2Encoding.field(bytes(32))
        val randomness = V2Encoding.field(bytes(32))
        val length = buffer.short.toInt() and 0xffff
        require(length <= MEMO_CAPACITY) { "V2 note memo too long" }
        val region = bytes(MEMO_CAPACITY)
        require(region.drop(length).all { it == 0.toByte() }) { "Nonzero V2 note padding" }
        val memo = V2Encoding.utf8(region.copyOf(length))
        val spend = V2Encoding.point(keys[0], keys[1])
        val view = V2Encoding.point(keys[2], keys[3])
        val address = ShieldedAddressCodec.encode(shieldedPrefix, EdwardsPoint(spend.x, spend.y), EdwardsPoint(view.x, view.y))
        val resolvedAsset = assetId ?: AssetId(GoClairveilCompat.denomFromAssetField(asset))
        if (assetId != null) require(GoClairveilCompat.assetIdField(assetId.value) == asset) { "V2 note asset mismatch" }
        return ClairveilNote(
            assetId = resolvedAsset,
            amount = amount,
            recipient = address,
            memo = memo.ifEmpty { null },
            assetField = asset,
            randomness = randomness
        ).also(::validate)
    }

    internal fun validate(note: ClairveilNote) { note.verifiedIdentity() }

    internal fun verifyOrigin(note: ClairveilNote): V2NoteIdentity {
        Amount128.fromBaseUnits(note.amount)
        require(V2Encoding.utf8(note.memo.orEmpty()).size <= MEMO_CAPACITY) { "V2 note memo exceeds 128 UTF-8 bytes" }
        // Decoding checks both canonical prime-order points; equality binds coordinates and compressed bytes.
        val recipient = ShieldedAddressCodec.decode(note.recipient.encoded)
        require(
            recipient.spendPublicKey == note.recipient.spendPublicKey && recipient.viewPublicKey == note.recipient.viewPublicKey &&
                recipient.encryptionPublicKey == note.recipient.encryptionPublicKey && recipient.prefix == note.recipient.prefix &&
                recipient.version == note.recipient.version && recipient.spendTag.contentEquals(note.recipient.spendTag) &&
                recipient.viewTag.contentEquals(note.recipient.viewTag)
        ) { "Note recipient/key mismatch" }
        require(
            note.assetId.value == GoClairveilCompat.denomFromAssetField(note.assetField) ||
                GoClairveilCompat.assetIdField(note.assetId.value) == note.assetField
        ) { "Note asset metadata mismatch" }
        V2Encoding.field(note.assetField)
        V2Encoding.field(note.randomness)
        val commitment = NoteCommitments.noteCommitment(note)
        val nullifier = V2Encoding.noteNullifier(note, commitment)
        require(commitment != Bytes32.from(ByteArray(32))) { "Zero note commitment" }
        require(nullifier != Bytes32.from(ByteArray(32))) { "Zero note nullifier" }
        return V2NoteIdentity(commitment, nullifier)
    }
}
