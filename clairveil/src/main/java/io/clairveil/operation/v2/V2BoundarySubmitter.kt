package io.clairveil.operation.v2

import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.requireCanonicalBlock
import io.clairveil.core.query.requireVerifiedUnspentAtHeight
import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Chain adapter integration. Only the transport is supplied by the adapter: the SDK runs mandatory
 * freshness and selected-nullifier checks before signing and after approval under one submission lock.
 * [sign] must prepare signed bytes without broadcasting, and [verifyNetwork] checks adapter-specific
 * network state at both boundaries.
 */
public class V2BoundarySubmitter(
    private val snapshots: AuditProofSnapshotSource,
    private val queries: ClairveilV2ReadQueries,
    private val privacyChainId: String,
    private val nowUnix: () -> Long,
    private val sign: suspend (VerifiedAuditProof) -> SignedTransaction,
    private val verifyNetwork: suspend () -> Unit = {}
) : ClairveilV2Submitter {
    private val submissions = Mutex()

    /** [broadcast] sends once, reports node acceptance, and independently validates the included execution result. */
    public class SignedTransaction(
        bytes: ByteArray,
        internal val expectedHash: String,
        internal val verifySigner: suspend () -> Unit,
        internal val broadcast: suspend (ByteArray, suspend (String) -> Unit) -> TxResult
    ) {
        private val encoded = bytes.copyOf()
        internal fun bytes() = encoded.copyOf()
        init { require(encoded.isNotEmpty() && expectedHash.isNotBlank()) }
    }

    override suspend fun submit(verified: VerifiedAuditProof, observer: PrivacySubmissionObserver): TxResult =
        submitChecked(verified, observer, null)

    /** The check cannot be supplied by the adapter or replace selected-nullifier validation. */
    @JvmSynthetic
    internal suspend fun submitWithSpendCheck(
        verified: VerifiedAuditProof,
        observer: PrivacySubmissionObserver,
        spend: V2SpendChecks
    ): TxResult = submitChecked(verified, observer, spend)

    @JvmSynthetic
    internal fun sharesReads(snapshots: AuditProofSnapshotSource, queries: ClairveilV2ReadQueries): Boolean =
        this.snapshots === snapshots && this.queries === queries

    private suspend fun submitChecked(
        verified: VerifiedAuditProof,
        observer: PrivacySubmissionObserver,
        spend: V2SpendChecks?
    ): TxResult = submissions.withLock {
        validateCurrent(verified, spend)
        val signed = sign(verified)
        currentCoroutineContext().ensureActive()
        signed.verifySigner()
        validateCurrent(verified, spend)
        observer.beforeBroadcast(signed.bytes(), signed.expectedHash)
        var accepted = false
        val result = signed.broadcast(signed.bytes()) { hash ->
            require(!accepted && hash.equals(signed.expectedHash, ignoreCase = true)) { "Acknowledgement does not match the signed transaction" }
            accepted = true
            observer.accepted(signed.expectedHash)
        }
        require(accepted && result.txHash.equals(signed.expectedHash, ignoreCase = true) && (result.heightOrBlock ?: 0) > 0) {
            "Missing matching successful committed result"
        }
        result
    }

    private suspend fun validateCurrent(verified: VerifiedAuditProof, spend: V2SpendChecks?) {
        currentCoroutineContext().ensureActive()
        verifyNetwork()
        val current: AuditProofSnapshot = withContext(Dispatchers.IO) { snapshots.load() }
        require(current.runtime.trust.chainId == privacyChainId) { "Runtime belongs to another chain" }
        verified.requireFresh(current, nowUnix())
        if (spend != null) {
            spend.requireFreshAt(verified, current)
        } else if (verified.intent.nullifiers.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                queries.requireVerifiedUnspentAtHeight(verified.intent.nullifiers, current.runtime.stateHeight)
                queries.requireCanonicalBlock(current.runtime.block, "Spend block changed during verification")
            }
        }
        verified.requireFresh(current, nowUnix())
        currentCoroutineContext().ensureActive()
    }
}
