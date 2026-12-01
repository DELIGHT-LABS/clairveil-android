package io.clairveil.core

import io.clairveil.core.account.PrivacyIdentityDeriver
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.note.NoteFactory
import io.clairveil.core.note.NoteSource
import io.clairveil.core.types.Bytes32

/** Identity and current note primitives only. Wallet workflows live in ClairveilWallet. */
public class ClairveilCore {
    /** [context] does not affect key derivation. Isolate accounts by network in the note store. */
    @Suppress("UNUSED_PARAMETER")
    public fun derivePrivacyMaterial(rootSeed: RootSeed, addressPrefix: String = "clairs", context: String = "clairveil"): PrivacyMaterial =
        PrivacyIdentityDeriver.derivePrivacyMaterial(rootSeed, addressPrefix)
    public fun createNote(assetId: AssetId, amount: BaseUnits, recipient: ShieldedAddress, memo: String? = null, source: NoteSource? = null): ClairveilNote =
        NoteFactory.createNote(assetId, amount, recipient, memo, source)
    public fun noteCommitment(note: ClairveilNote): Bytes32 = NoteCommitments.noteCommitment(note)
    public fun nullifier(note: ClairveilNote): Bytes32 = V2Encoding.noteNullifier(note)

    public companion object {
        public fun buildRootSigningMessage(address: String, transparentPubKey: ByteArray): ByteArray = GoClairveilCompat.buildRootSigningMessage(address, transparentPubKey)
        public fun computeRootSeed(address: String, transparentPubKey: ByteArray, signature: ByteArray): ByteArray = GoClairveilCompat.computeRootSeed(address, transparentPubKey, signature)
    }
}
