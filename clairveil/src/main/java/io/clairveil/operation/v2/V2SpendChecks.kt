package io.clairveil.operation.v2

import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.exactNullifierStatusesAtHeight
import io.clairveil.core.query.requireCanonicalBlock
import io.clairveil.core.query.requireVerifiedUnspentAtHeight
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Approval holds only read sources and checks, never a proof session or a plaintext input list. */
internal class V2SpendChecks(
    private val queries: ClairveilV2ReadQueries,
    private val snapshots: AuditProofSnapshotSource,
    private val nowUnix: () -> Long,
    private val verifyRoot: (suspend (AuditProofSnapshot) -> Unit)?,
    private val verifyCanonical: (suspend (AuditProofSnapshot) -> Unit)?
) {
    fun sharesReads(submitter: V2BoundarySubmitter): Boolean = submitter.sharesReads(snapshots, queries)

    suspend fun load(): AuditProofSnapshot = withContext(Dispatchers.IO) { snapshots.load() }

    suspend fun verifySelected(selected: List<Bytes32>, current: AuditProofSnapshot, allowKnownSpent: Boolean = false): Set<Bytes32> =
        withContext(Dispatchers.IO) {
            val pinned = current.runtime.block != null
            suspend fun checkSelected(): Set<Bytes32> {
                if (allowKnownSpent && pinned && verifyRoot != null && verifyCanonical != null) {
                    val statuses = queries.exactNullifierStatusesAtHeight(selected, current.runtime.stateHeight)
                    require(statuses.all { it.verifiedUnspent || it.used }) { "Selected V2 input usage is unknown" }
                    return statuses.filter { it.used }.map { it.nullifier }.toSet()
                }
                queries.requireVerifiedUnspentAtHeight(selected, current.runtime.stateHeight)
                return emptySet()
            }
            val spent = if (pinned && verifyRoot != null) {
                coroutineScope {
                    val selectedInputs = async { checkSelected() }
                    verifyRoot(current)
                    selectedInputs.await()
                }
            } else {
                checkSelected().also { verifyRoot?.invoke(current) }
            }
            // Recheck canonical evidence after both reads, not while either is still in flight.
            if (verifyCanonical != null) {
                verifyCanonical(current)
            } else {
                queries.requireCanonicalBlock(current.runtime.block, "Spend block changed during verification")
            }
            currentCoroutineContext().ensureActive()
            spent
        }

    suspend fun requireFresh(proof: VerifiedAuditProof) = requireFreshAt(proof, load())

    suspend fun requireFreshAt(proof: VerifiedAuditProof, current: AuditProofSnapshot) {
        proof.requireFresh(current, nowUnix())
        verifySelected(proof.intent.nullifiers, current)
        proof.requireFresh(current, nowUnix())
        currentCoroutineContext().ensureActive()
    }
}
