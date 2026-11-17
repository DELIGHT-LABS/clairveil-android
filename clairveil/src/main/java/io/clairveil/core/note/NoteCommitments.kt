package io.clairveil.core.note

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

internal object NoteCommitments {
    internal fun noteCommitment(note: ClairveilNote): Bytes32 {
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

    internal fun nullifier(note: ClairveilNote, material: PrivacyMaterial, scope: String = "default"): Bytes32 {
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
}
