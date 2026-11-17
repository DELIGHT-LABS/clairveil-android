package io.clairveil.core.transaction.v2

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.disclosure.PreparedDisclosure
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.disclosure.v2.V2DisclosureCodec
import io.clairveil.core.disclosure.v2.V2DisclosurePlaintext
import io.clairveil.core.disclosure.v2.V2DisclosurePlane
import io.clairveil.core.disclosure.v2.V2DisclosureService
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

public class V2OutputBuilder {
    private val core = NoteCommitments
    private val noteCipher = V2NoteCipher()
    public fun prepare(
        kind: AuditKind,
        note: ClairveilNote,
        owner: PrivacyMaterial,
        outputIndex: Int,
        userDisclosure: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(),
        includeSelfView: Boolean = true
    ): V2OutputPreparation {
        require(kind != AuditKind.WITHDRAW)
        val recovery = if (kind == AuditKind.DEPOSIT) noteCipher.encryptDeposit(note, owner) else noteCipher.encryptTransfer(note, outputIndex)
        val commitment = core.noteCommitment(note)
        val disclosed = kind == AuditKind.BATCH_TRANSFER || kind == AuditKind.TRANSFER && outputIndex == 0
        if (!disclosed) {
            require(userDisclosure.policy == TransferDisclosurePolicy.ALL_PRIVATE && userDisclosure.mode == UserDisclosureMode.NONE)
            if (kind == AuditKind.TRANSFER) {
                require(
                    note.receiverSpendPubKeyX == owner.shieldedAddress.spendPublicKey?.x &&
                        note.receiverSpendPubKeyY == owner.shieldedAddress.spendPublicKey?.y &&
                        note.receiverViewPubKeyX == owner.shieldedAddress.viewPublicKey?.x &&
                        note.receiverViewPubKeyY == owner.shieldedAddress.viewPublicKey?.y
                ) { "Transfer change must return to the owner" }
            }
            val output = V2OutputEffect(commitment, recovery.envelope.toByteArray(), recovery.viewTag)
            output.validate(kind, outputIndex)
            return V2OutputPreparation(output, Bytes32.from(ByteArray(32)), Bytes32.from(ByteArray(32)))
        }
        fun fresh(excluded: Set<BigInteger>): BigInteger {
            var value: BigInteger
            do { value = GoClairveilCompat.randomFieldElement() } while (value.signum() == 0 || value in excluded)
            return value
        }
        val userBlinding = if (userDisclosure.policy == TransferDisclosurePolicy.ALL_PRIVATE) BigInteger.ZERO else fresh(setOf(note.randomness))
        val fullBlinding = fresh(setOf(note.randomness, userBlinding))
        fun payload(full: Boolean): V2DisclosurePlaintext {
            val bitmap = if (full) 7 else userDisclosure.policy.wireValue
            return V2DisclosurePlaintext(
                if (full) V2DisclosurePlane.FULL else V2DisclosurePlane.USER,
                outputIndex.toLong(), if (full) V2DisclosurePlaintext.FULL_MARKER else bitmap.toLong(),
                commitment, if ((bitmap and 1) != 0) Amount128.fromBaseUnits(note.amount) else Amount128.ZERO,
                Bytes32.from(V2Encoding.field(note.assetField)),
                if ((bitmap and 4) != 0) owner.shieldedAddress.spendPublicKey else null,
                if ((bitmap and 4) != 0) owner.shieldedAddress.viewPublicKey else null,
                if ((bitmap and 2) != 0) V2Encoding.point(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY) else null,
                if ((bitmap and 2) != 0) V2Encoding.point(note.receiverViewPubKeyX, note.receiverViewPubKeyY) else null,
                Bytes32.from(V2Encoding.field(if (full) fullBlinding else userBlinding))
            )
        }
        val full = payload(true)
        val user = if (userDisclosure.policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            require(userDisclosure.mode == UserDisclosureMode.NONE && userDisclosure.targetPubKey.isEmpty())
            PreparedDisclosure(null)
        } else {
            V2DisclosureService.prepareUser(
                payload(false),
                userDisclosure.mode,
                userDisclosure.targetPubKey.takeIf { it.isNotEmpty() }?.let(Bytes32::from),
                kind
            )
        }
        val self = if (includeSelfView) {
            V2DisclosureService.prepareSelfView(
                full,
                requireNotNull(owner.disclosurePublicKey).compressed,
                kind
            ).payload
        } else {
            ByteArray(0)
        }
        val effect = V2OutputEffect(
            commitment, recovery.envelope.toByteArray(), recovery.viewTag,
            userDisclosure.policy.wireValue, userDisclosure.mode, user.digest, user.targetPubKey, user.payload,
            V2DisclosureCodec.digest(full, kind), self
        )
        effect.validate(kind, outputIndex)
        return V2OutputPreparation(effect, Bytes32.from(V2Encoding.field(userBlinding)), Bytes32.from(V2Encoding.field(fullBlinding)))
    }
}
