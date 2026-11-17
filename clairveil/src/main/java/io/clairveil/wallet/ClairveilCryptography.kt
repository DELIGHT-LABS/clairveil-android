package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditEncryptionProvider
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.note.v2.V2NoteRecoveryProvider
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.transaction.v2.V2OutputPreparation
import io.clairveil.prover.v2.GnarkAuditWitness

/** Trusted secret-operation backend, shared by both chain adapters. Never a DApp/plugin boundary. */
public interface ClairveilCryptography : V2NoteRecoveryProvider {
    public val auditEncryption: AuditEncryptionProvider
    public fun createNote(asset: AssetId, amount: BaseUnits, recipient: ShieldedAddress, memo: String? = null): ClairveilNote
    public fun prepareOutput(kind: AuditKind, note: ClairveilNote, owner: PrivacyMaterial, index: Int, disclosure: TransferDisclosureOptions, selfView: Boolean): V2OutputPreparation
    public suspend fun witness(prepared: AuditProofPreparation, owner: PrivacyMaterial, inputs: List<SpendableNote>, outputs: List<ClairveilNote>, preparations: List<V2OutputPreparation>): GnarkAuditWitness
}
