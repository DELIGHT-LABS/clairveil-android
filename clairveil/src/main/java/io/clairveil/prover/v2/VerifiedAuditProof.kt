package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditAuthorizationV2
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.proof.v2.AuditPublicInputs

/** Only issued after mandatory local verification. Not a chain submission or receipt. */
public class VerifiedAuditProof internal constructor(
    public val snapshot: AuditProofSnapshot,
    public val intent: AuditProofIntent,
    public val publicInputs: AuditPublicInputs,
    public val audit: AuditAuthorizationV2,
    proof: ByteArray
) {
    private val encoded = proof.copyOf()
    public val proof: ByteArray get() = encoded.copyOf()

    /** Chain adapters must recheck the namespace and expiry immediately before submission. */
    public fun requireFresh(current: AuditProofSnapshot, nowUnix: Long = System.currentTimeMillis() / 1000) {
        require(
            snapshot.sameNamespace(current) && current.runtime.stateHeight >= snapshot.runtime.stateHeight &&
                !current.runtime.schedule.halted && nowUnix >= 0 && nowUnix < intent.expiresAtUnix
        ) { "Verified audit proof is stale" }
    }
}
