package io.clairveil.operation.v2

import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.VerifiedAuditProof

internal class V2SpendApproval(private val submitter: ClairveilV2Submitter, private val checks: V2SpendChecks) {
    suspend fun submit(proof: VerifiedAuditProof, observer: PrivacySubmissionObserver) =
        if (submitter is V2BoundarySubmitter && checks.sharesReads(submitter)) {
            submitter.submitWithSpendCheck(proof, observer, checks)
        } else {
            checks.requireFresh(proof)
            submitter.submit(
                proof,
                object : PrivacySubmissionObserver by observer {
                    override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) {
                        // The signer may have suspended for approval. Check before the journal's write-ahead marker.
                        checks.requireFresh(proof)
                        observer.beforeBroadcast(signedTransaction, expectedTxHash)
                    }
                }
            )
        }
}
