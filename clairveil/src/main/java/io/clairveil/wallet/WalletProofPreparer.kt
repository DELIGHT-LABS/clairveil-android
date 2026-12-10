package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.transaction.v2.V2OutputPreparation
import io.clairveil.core.types.Bytes32
import io.clairveil.operation.v2.ClairveilV2OperationPreparer
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.prover.v2.AuditFieldProofSession
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.AuditWitnessProvider
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.reservation.ClairveilNoteReservationManager
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

internal class WalletProofPreparer(
    private val material: PrivacyMaterial,
    private val api: ClairveilPrivacyReadApi,
    private val storage: ClairveilStorage,
    private val proving: ClairveilProving,
    private val snapshots: AuditProofSnapshotSource,
    private val reservations: ClairveilNoteReservationManager,
    private val submitter: ClairveilV2Submitter,
    private val nowUnix: () -> Long
) {
    fun requireEnabled(kind: AuditKind) = proving.artifacts.requireEnabled(AuditFieldCircuit.forKind(kind))

    suspend fun prepare(
        snapshot: AuditProofSnapshot,
        kind: AuditKind,
        action: ClairveilTransactionAction,
        inputs: List<SpendableNote>,
        outputs: List<ClairveilNote>,
        expiresAtUnix: Long,
        principal: ByteArray = ByteArray(0),
        disclosure: List<TransferDisclosureOptions> = List(outputs.size) { TransferDisclosureOptions.allPrivate() },
        selfView: Boolean = true,
        relayed: Boolean = false,
        helper: HelperChainEvidence? = null,
        allowCompanionReselection: Boolean = false
    ): ClairveilPreparedTransaction {
        requireEnabled(kind)
        require(expiresAtUnix > nowUnix()) { "Transaction already expired" }
        material.requireOpen()
        val preparations = mutableListOf<V2OutputPreparation>()
        try {
            require(disclosure.size == outputs.size)
            outputs.forEachIndexed { i, note ->
                val output = proving.cryptography.prepareOutput(kind, note, material, i, disclosure[i], selfView)
                preparations += output
                val effect = output.effect
                effect.validate(kind, i)
                require(effect.commitment == note.verifiedIdentity().commitment) { "Crypto backend changed output commitment" }
                if (kind == AuditKind.BATCH_TRANSFER || kind == AuditKind.TRANSFER && i == 0) {
                    require(
                        effect.userPrivacyPolicy == disclosure[i].policy.wireValue && effect.userDisclosureMode == disclosure[i].mode &&
                            effect.userDisclosureTargetPubKey.contentEquals(disclosure[i].targetPubKey)
                    ) { "Crypto backend changed disclosure intent" }
                    require(effect.selfViewDisclosurePayload.isNotEmpty() == selfView) { "Crypto backend changed self-view intent" }
                }
            }
            val publicNote = if (kind == AuditKind.DEPOSIT) outputs.single() else if (kind == AuditKind.WITHDRAW) inputs.single().note else null
            val intent = AuditProofIntent(
                kind,
                expiresAtUnix,
                inputs.firstOrNull()?.merklePath?.root,
                inputs.map { requireNotNull(it.nullifier) },
                preparations.map { it.effect },
                publicNote?.let { Amount128.fromBaseUnits(it.amount) },
                publicNote?.let { Bytes32.from(V2Encoding.field(it.assetField)) },
                principal
            )
            val prepared = AuditPlaintext.fromNotes(kind, inputs.map { it.note }, outputs).use {
                AuditProofPreparation.prepare(snapshot, intent, it, proving.cryptography.auditEncryption)
            }
            val session = AuditFieldProofSession(
                proving.prover,
                AuditWitnessProvider { proving.cryptography.witness(it, material, inputs, outputs, preparations) },
                snapshots,
                proving.artifacts,
                nowUnix = nowUnix
            )
            val details = ClairveilTransactionDetails(
                (inputs.firstOrNull()?.note ?: outputs.first()).assetId,
                inputs.size,
                outputs.map { TransferRecipient(it.recipient, it.assetId, it.amount, it.memo) },
                intent.publicAmount,
                intent.principal
            )
            if (kind != AuditKind.DEPOSIT) {
                val evidence = WalletSpendEvidence(material, api, SpendRootCheck(inputs), helper)
                val operation = ClairveilV2OperationPreparer(session, api, snapshots, reservations, submitter, nowUnix)
                    .prepareSpend(
                        prepared,
                        inputs,
                        relayed,
                        allowCompanionReselection = allowCompanionReselection,
                        verifyCanonical = evidence::verifyCanonical,
                        verifyRoot = evidence::verifyRoot
                    )
                val journal = try { storage.journal(ClairveilTransactionRecord(operation.operationId, operation.payloadHash, action, expiresAtUnix, relayed)) } catch (error: Throwable) {
                    try { withContext(NonCancellable) { operation.discard() } } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }; throw error
                }
                return ClairveilPreparedTransaction(
                    action,
                    operation.operationId,
                    operation.payloadHash,
                    operation.request,
                    details,
                    { operation.submit(journal) },
                    { operation.discard() },
                    if (relayed) ({ operation.handoff(operation.payloadHash) }) else null
                )
            }
            val verified = session.prove(prepared)
            val hash = Hex.encode(CryptoPrimitives.sha256("clairveil.android.audit-effect.v2".encodeToByteArray() + verified.snapshot.artifactHash.toByteArray() + verified.publicInputs.fields.flatMap { it.toByteArray().toList() }.toByteArray()))
            val id = "deposit:${UUID.randomUUID()}"
            val journal = storage.journal(ClairveilTransactionRecord(id, hash, action, expiresAtUnix, false))
            val writer = submitter // Do not capture the proof preparer in the approval callback.
            return ClairveilPreparedTransaction(action, id, hash, verified, details, { writer.submit(verified, journal) }, {})
        } finally { preparations.forEach { it.close() } }
    }
}
