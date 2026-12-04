package io.clairveil.operation.v2

import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.operation.ClairveilPreparedOperation
import io.clairveil.prover.v2.AuditFieldProofSession
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import io.clairveil.reservation.AuditReservationBinding
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationBatch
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
    ): ClairveilPreparedOperation<VerifiedAuditProof> = prepareSpend(prepared, inputs, relayedWithdraw, verifyRoot = null)

    internal suspend fun prepareSpend(
        prepared: AuditProofPreparation,
        inputs: List<SpendableNote>,
        relayedWithdraw: Boolean,
        allowCompanionReselection: Boolean = false,
        verifyCanonical: (suspend (AuditProofSnapshot) -> Unit)? = null,
        verifyRoot: (suspend (AuditProofSnapshot) -> Unit)?
    ): ClairveilPreparedOperation<VerifiedAuditProof> {
        val intent = prepared.intent
        val selected = intent.nullifiers
        val checks = V2SpendChecks(queries, snapshots, nowUnix, verifyRoot, verifyCanonical)
        // A low-level caller can supply a separate source for spend checks; still honor it.
        val sharedSource = proofs.usesSnapshotSource(snapshots)
        suspend fun spendSnapshot(boundary: AuditProofSnapshot) = if (sharedSource) boundary else checks.load()
        suspend fun checkPreparation(current: AuditProofSnapshot, allowKnownSpent: Boolean = false) {
            require(prepared.validFor(current, nowUnix())) { "Stale V2 spend preparation" }
            val spent = checks.verifySelected(selected, current, allowKnownSpent)
            require(prepared.validFor(current, nowUnix())) { "Stale V2 spend preparation" }
            if (spent.isNotEmpty()) throw SelectedInputsAlreadySpent(spent)
        }
        var batch: NoteReservationBatch? = null
        try {
            val verified = proofs.proveGuarded(
                prepared,
                reserve = { boundary ->
                    // The session claims the attempt before any validation/reservation side effects.
                    require(intent.kind != AuditKind.DEPOSIT) { "Deposit has no input-note reservation; use the proof session and V2 submitter directly" }
                    require(!relayedWithdraw || intent.kind == AuditKind.WITHDRAW) { "Only the final withdraw may be relayed" }
                    require(inputs.size == selected.size && inputs.map { it.nullifier } == selected)
                    Amount128.sum(inputs.map { it.note.amount })
                    inputs.forEach { input ->
                        val identity = input.note.verifiedIdentity()
                        require(identity.commitment == input.commitment && identity.nullifier == input.nullifier)
                        require(input.merklePath.root == intent.merkleRoot) { "Input path belongs to a different proof root" }
                    }
                    val binding = AuditReservationBinding.from(prepared.snapshot, intent.expiresAtUnix)
                    val current = spendSnapshot(boundary)
                    require(binding.validFor(current, nowUnix())) { "Stale V2 spend reservation" }
                    checkPreparation(current, allowKnownSpent = allowCompanionReselection)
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
                },
                checkSpend = { boundary -> checkPreparation(spendSnapshot(boundary)) }
            )
            var ready = reservations.renewLease(requireNotNull(batch))
            val bytes = "clairveil.android.audit-effect.v2".encodeToByteArray() +
                verified.snapshot.artifactHash.toByteArray() + verified.publicInputs.fields.flatMap { it.toByteArray().toList() }.toByteArray()
            val hash = Hex.encode(CryptoPrimitives.sha256(bytes))
            ready = reservations.markProofReady(ready, hash)
            val approval = V2SpendApproval(submitter, checks)
            return ClairveilPreparedOperation(
                request = verified,
                manager = reservations,
                reservation = ready,
                submitter = approval::submit,
                handoffAllowed = relayedWithdraw,
                beforeHandoff = checks::requireFresh
            )
        } catch (error: Throwable) {
            batch?.let { reserved ->
                runCatching { withContext(NonCancellable) { reservations.releaseReservedOrProving(reserved) } }
                    .exceptionOrNull()?.let(error::addSuppressed)
            }
            throw error
        }
    }
}
