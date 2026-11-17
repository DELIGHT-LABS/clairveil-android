package io.clairveil.prover.v2

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.prover.v2.gnark.GnarkAuditProofVerifier
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One proving attempt: freshness -> witness -> trusted prover -> freshness -> local verification. */
public class AuditFieldProofSession(
    private val prover: AuditFieldProver,
    private val witnesses: AuditWitnessProvider,
    private val snapshots: AuditProofSnapshotSource,
    private val artifacts: AuditVerifierArtifacts,
    private val verifier: AuditProofVerifier = GnarkAuditProofVerifier(),
    private val nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
) {
    /**
     * Takes ownership before the optional trusted reservation hook runs. Failed or concurrent callers
     * cannot clear another attempt's secrets. The hook must not persist witness material.
     */
    public suspend fun prove(
        prepared: AuditProofPreparation,
        beforeWitness: (suspend () -> Unit)? = null
    ): VerifiedAuditProof {
        // A competing caller must not clear the first caller's in-flight preparation.
        prepared.claim()
        try {
            currentCoroutineContext().ensureActive()
            fresh(prepared)
            if (beforeWitness != null) {
                beforeWitness()
                currentCoroutineContext().ensureActive()
                fresh(prepared)
            }
            val witness = witnesses.build(prepared)
            witness.use {
                AuditFieldProofRequest.create(prepared, it).use { request ->
                    fresh(prepared)
                    val response = prover.prove(request)
                    response.requireBinding(request)
                    currentCoroutineContext().ensureActive()
                    fresh(prepared)
                    val circuit = prepared.publicInputs.circuit
                    val valid = verifier.verify(
                        circuit,
                        artifacts.verifyingKey(circuit),
                        GnarkAuditWitness.publicWitnessBytes(prepared.publicInputs),
                        response.proof
                    )
                    if (!valid) {
                        throw ClairveilException(
                            ClairveilErrorCode.INVALID_PROVER_RESPONSE,
                            "Local audit proof verification failed"
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    fresh(prepared)
                    return VerifiedAuditProof(
                        prepared.snapshot,
                        prepared.intent,
                        prepared.publicInputs,
                        prepared.authorization(),
                        response.proof
                    )
                }
            }
        } finally {
            prepared.close()
        }
    }

    private suspend fun fresh(prepared: AuditProofPreparation): AuditProofSnapshot = snapshots.load().also {
        require(artifacts.snapshot(it.runtime).artifactHash == it.artifactHash && it.artifactHash == artifacts.manifestHash)
        require(prepared.validFor(it, nowUnix())) { "Audit preparation is stale or expired" }
    }
}
