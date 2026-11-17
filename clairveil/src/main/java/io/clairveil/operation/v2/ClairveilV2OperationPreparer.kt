package io.clairveil.operation.v2

import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.requireVerifiedUnspentAtHeight
import io.clairveil.operation.ClairveilPreparedOperation
import io.clairveil.prover.v2.AuditFieldProofSession
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import io.clairveil.reservation.AuditReservationBinding
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationBatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Shared V2 spend lifecycle; no coin selection, chain encoding, secret persistence or automatic signing. */
public class ClairveilV2OperationPreparer(
    private val proofs: AuditFieldProofSession,
    private val queries: ClairveilV2ReadQueries,
    private val snapshots: AuditProofSnapshotSource,
    private val reservations: ClairveilNoteReservationManager,
    private val submitter: ClairveilV2Submitter,
    private val nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
) {
    /** Takes ownership even on preflight failure. Only a final withdrawal may be handed to a relayer. */
    public suspend fun prepareSpend(
        prepared: AuditProofPreparation,
        inputs: List<SpendableNote>,
        relayedWithdraw: Boolean = false
    ): ClairveilPreparedOperation<VerifiedAuditProof> {
        var batch: NoteReservationBatch? = null
        try {
            val verified = proofs.prove(prepared) {
                // The session claims the attempt before any validation/reservation side effects.
                val intent = prepared.intent
                require(intent.kind != AuditKind.DEPOSIT) { "Deposit has no input-note reservation; use the proof session and V2 submitter directly" }
                require(!relayedWithdraw || intent.kind == AuditKind.WITHDRAW) { "Only the final withdraw may be relayed" }
                require(inputs.size == intent.nullifiers.size && inputs.map { it.nullifier } == intent.nullifiers)
                Amount128.sum(inputs.map { it.note.amount })
                inputs.forEach { input ->
                    V2NoteCodec.validate(input.note)
                    require(NoteCommitments.noteCommitment(input.note) == input.commitment && V2Encoding.noteNullifier(input.note) == input.nullifier)
                    require(input.merklePath.root == intent.merkleRoot) { "Input path belongs to a different proof root" }
                }
                val binding = AuditReservationBinding.from(prepared.snapshot, intent.expiresAtUnix)
                val current = withContext(Dispatchers.IO) { snapshots.load() }
                require(prepared.validFor(current, nowUnix()) && binding.validFor(current, nowUnix())) { "Stale V2 spend preparation" }
                withContext(Dispatchers.IO) { queries.requireVerifiedUnspentAtHeight(intent.nullifiers, current.runtime.stateHeight) }
                currentCoroutineContext().ensureActive()
                val kind = when (intent.kind) {
                    AuditKind.WITHDRAW -> if (relayedWithdraw) ClairveilNoteReservationManager.KIND_RELAY_WITHDRAW else ClairveilNoteReservationManager.KIND_WITHDRAW
                    AuditKind.TRANSFER -> ClairveilNoteReservationManager.KIND_TRANSFER
                    AuditKind.BATCH_TRANSFER -> ClairveilNoteReservationManager.KIND_BATCH_TRANSFER
                    else -> error("Not a spend")
                }
                // A committed database transaction must not lose its rollback handle on dispatcher return.
                withContext(NonCancellable) {
                    batch = reservations.prepareSpendableReservation(inputs, kind, metadata = binding.metadata())
                }
            }
            checkCurrent(verified)
            var ready = reservations.renewLease(requireNotNull(batch))
            val bytes = "clairveil.android.audit-effect.v2".encodeToByteArray() +
                verified.snapshot.artifactHash.toByteArray() + verified.publicInputs.fields.flatMap { it.toByteArray().toList() }.toByteArray()
            val hash = Hex.encode(CryptoPrimitives.sha256(bytes))
            ready = reservations.markProofReady(ready, hash)
            return ClairveilPreparedOperation(
                request = verified,
                manager = reservations,
                reservation = ready,
                submitter = { proof, observer -> checkCurrent(proof); submitter.submit(proof, observer) },
                handoffAllowed = relayedWithdraw,
                beforeHandoff = ::checkCurrent
            )
        } catch (error: Throwable) {
            batch?.let { reserved ->
                runCatching { withContext(NonCancellable) { reservations.releaseReservedOrProving(reserved) } }
                    .exceptionOrNull()?.let(error::addSuppressed)
            }
            throw error
        }
    }

    private suspend fun checkCurrent(verified: VerifiedAuditProof) {
        val current = withContext(Dispatchers.IO) { snapshots.load() }
        verified.requireFresh(current, nowUnix())
        withContext(Dispatchers.IO) { queries.requireVerifiedUnspentAtHeight(verified.intent.nullifiers, current.runtime.stateHeight) }
        currentCoroutineContext().ensureActive()
    }
}
