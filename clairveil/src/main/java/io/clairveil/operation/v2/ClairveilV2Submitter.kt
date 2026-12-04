package io.clairveil.operation.v2

import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.VerifiedAuditProof

/** A chain adapter submits the exact verified effects after host transaction-signature approval. */
public fun interface ClairveilV2Submitter {
    /**
     * Call [PrivacySubmissionObserver.beforeBroadcast] after approval but before sending; abort if it fails.
     * Return a [TxResult] only for independently verified successful included execution of the exact signed
     * effect, with its matching hash and committed height. Node acceptance is neither execution nor
     * a guarantee of deployment-specific finality.
     */
    public suspend fun submit(verified: VerifiedAuditProof, observer: PrivacySubmissionObserver): TxResult
}
