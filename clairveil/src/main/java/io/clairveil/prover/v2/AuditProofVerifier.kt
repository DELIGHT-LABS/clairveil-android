package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditFieldCircuit

/** Required trusted local Groth16 verifier. No framing-only or remote verification fallback is supplied. */
public fun interface AuditProofVerifier {
    public suspend fun verify(circuit: AuditFieldCircuit, verifyingKey: ByteArray, publicWitness: ByteArray, proof: ByteArray): Boolean
}
