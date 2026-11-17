package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditProofPreparation

/** Trusted normal-note/path/signature relation builder. Never construct witnesses from untrusted DApp JSON. */
public fun interface AuditWitnessProvider {
    public suspend fun build(prepared: AuditProofPreparation): GnarkAuditWitness
}
