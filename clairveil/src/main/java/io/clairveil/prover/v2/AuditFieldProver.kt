package io.clairveil.prover.v2

public fun interface AuditFieldProver {
    public suspend fun prove(request: AuditFieldProofRequest): UnverifiedAuditProof
}
