package io.clairveil.core.note.v2

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.types.Bytes32
import java.math.BigInteger
import java.security.MessageDigest

/** Development/conformance JVM backend; BigInteger secret arithmetic is not constant-time. */
public class V2NoteCipher : V2NoteRecoveryProvider {
    private val core = NoteCommitments

    /** Bind recovered plaintext to the scan output, not merely a successfully decrypted envelope. */
    override fun recover(recovery: V2NoteRecovery, material: PrivacyMaterial, expectedCommitment: Bytes32, outputIndex: Int, assetId: AssetId?): ClairveilNote? {
        require(outputIndex in 0..31)
        material.requireOpen()
        if (recovery.envelope.kind == V2EnvelopeKind.DEPOSIT_NOTE) require(outputIndex == 0)
        return try {
            if (recovery.envelope.kind == V2EnvelopeKind.TRANSFER_NOTE) {
                val scalar = material.viewKey.useBytes { BigInteger(1, it) }
                require(scalar.signum() > 0 && scalar < GoClairveilCompat.curveOrder)
                val ephemeral = GoClairveilCompat.decodePoint(recovery.envelope.ciphertext().copyOf(32))
                val shared = GoClairveilCompat.scalarMultiply(ephemeral, scalar)
                if (!MessageDigest.isEqual(GoClairveilCompat.deriveViewTag(shared, expectedCommitment.toByteArray(), outputIndex), recovery.viewTag)) return null
            }
            decrypt(recovery.envelope, material, assetId)?.takeIf { core.noteCommitment(it) == expectedCommitment }
        } catch (_: Exception) { null }
    }
    public fun encryptDeposit(note: ClairveilNote, material: PrivacyMaterial): V2NoteRecovery {
        require(owned(note, material)) { "Deposit recovery must belong to the funding privacy account" }
        material.requireOpen()
        val plain = V2NoteCodec.encode(note)
        var key: ByteArray? = null
        try {
            key = depositKey(material)
            val nonce = CryptoPrimitives.randomBytes(12)
            return V2NoteRecovery(
                V2EncryptedEnvelope.wrap(
                    V2EnvelopeKind.DEPOSIT_NOTE,
                    nonce + CryptoPrimitives.aesGcmEncrypt(key, nonce, plain, ByteArray(0))
                )
            )
        } finally {
            plain.fill(0)
            key?.fill(0)
        }
    }
    public fun encryptTransfer(note: ClairveilNote, outputIndex: Int): V2NoteRecovery {
        require(outputIndex in 0..31) { "Output index out of range" }
        val plain = V2NoteCodec.encode(note)
        try {
            val result = GoClairveilCompat.asymEncryptWithViewTag(
                plain,
                EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY),
                core.noteCommitment(note).toByteArray(),
                outputIndex
            )
            return V2NoteRecovery(V2EncryptedEnvelope.wrap(V2EnvelopeKind.TRANSFER_NOTE, result.ciphertext), result.viewTag)
        } finally { plain.fill(0) }
    }
    public fun decrypt(envelope: V2EncryptedEnvelope, material: PrivacyMaterial, assetId: AssetId? = null): ClairveilNote? {
        material.requireOpen()
        require(envelope.kind == V2EnvelopeKind.DEPOSIT_NOTE || envelope.kind == V2EnvelopeKind.TRANSFER_NOTE) { "Not a note recovery envelope" }
        var plain: ByteArray? = null
        return try {
            val raw = envelope.ciphertext()
            plain = if (envelope.kind == V2EnvelopeKind.DEPOSIT_NOTE) {
                val key = depositKey(material)
                try { CryptoPrimitives.aesGcmDecrypt(key, raw.copyOf(12), raw.copyOfRange(12, raw.size), ByteArray(0)) } finally { key.fill(0) }
            } else {
                val scalar = material.viewKey.useBytes { BigInteger(1, it) }
                require(scalar.signum() > 0 && scalar < GoClairveilCompat.curveOrder)
                GoClairveilCompat.asymDecrypt(raw, scalar)
            }
            V2NoteCodec.decode(plain, assetId, material.shieldedAddress.prefix).takeIf { owned(it, material) }
        } catch (_: Exception) { null } finally { plain?.fill(0) }
    }
    private fun depositKey(material: PrivacyMaterial): ByteArray {
        val seed = material.rootSeed.exportBytes()
        return try { CryptoPrimitives.sha256(seed) } finally { seed.fill(0) }
    }

    private fun owned(note: ClairveilNote, material: PrivacyMaterial): Boolean {
        val spend = material.shieldedAddress.spendPublicKey ?: return false
        val view = material.shieldedAddress.viewPublicKey ?: return false
        return note.receiverSpendPubKeyX == spend.x && note.receiverSpendPubKeyY == spend.y &&
            note.receiverViewPubKeyX == view.x && note.receiverViewPubKeyY == view.y
    }
}
