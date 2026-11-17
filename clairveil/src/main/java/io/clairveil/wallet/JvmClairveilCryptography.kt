package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteFactory
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.transaction.v2.V2OutputBuilder
import io.clairveil.core.transaction.v2.V2OutputPreparation
import io.clairveil.prover.v2.AuditOwnerSigner
import io.clairveil.prover.v2.GnarkAuditWitness
import io.clairveil.prover.v2.JvmAuditWitnessBuilder

/** Explicit development backend. Not constant-time and does not guarantee JVM secret erasure. */
public class JvmClairveilCryptography private constructor() :
    ClairveilCryptography,
    io.clairveil.core.note.v2.V2NoteRecoveryProvider by V2NoteCipher() {
    override val auditEncryption: io.clairveil.core.audit.v2.AuditEncryptionProvider = AuditFieldCipher.developmentJvm()
    override fun createNote(asset: AssetId, amount: BaseUnits, recipient: ShieldedAddress, memo: String?): ClairveilNote = NoteFactory().createNote(asset, amount, recipient, memo)
    override fun prepareOutput(kind: AuditKind, note: ClairveilNote, owner: PrivacyMaterial, index: Int, disclosure: TransferDisclosureOptions, selfView: Boolean): V2OutputPreparation =
        V2OutputBuilder().prepare(kind, note, owner, index, disclosure, selfView)
    override suspend fun witness(prepared: AuditProofPreparation, owner: PrivacyMaterial, inputs: List<SpendableNote>, outputs: List<ClairveilNote>, preparations: List<V2OutputPreparation>): GnarkAuditWitness =
        JvmAuditWitnessBuilder().build(prepared, inputs, outputs, preparations, AuditOwnerSigner { message -> owner.spendKey.useBytes { GoClairveilCompat.signNoteHash(java.math.BigInteger(1, message.toByteArray()), java.math.BigInteger(1, it)) } })

    public companion object {
        public fun forDevelopmentOnly(): JvmClairveilCryptography = JvmClairveilCryptography()
    }
}
