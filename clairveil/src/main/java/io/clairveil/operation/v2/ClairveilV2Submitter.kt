package io.clairveil.operation.v2

import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.VerifiedAuditProof

/** A chain adapter submits the exact verified effects after host transaction-signature approval. */
public fun interface ClairveilV2Submitter {
    public suspend fun submit(verified: VerifiedAuditProof, observer: PrivacySubmissionObserver): TxResult
}
