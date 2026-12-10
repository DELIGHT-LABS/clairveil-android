package io.clairveil.prover.v2

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditFieldCircuit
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
    ): VerifiedAuditProof = proveGuarded(prepared, if (beforeWitness == null) null else { _ -> beforeWitness() })

    internal fun usesSnapshotSource(source: AuditProofSnapshotSource): Boolean = snapshots === source

    /** Spend guards use the freshly loaded snapshot at each boundary, never the planning snapshot. */
    internal suspend fun proveGuarded(
        prepared: AuditProofPreparation,
        reserve: (suspend (AuditProofSnapshot) -> Unit)?,
        checkSpend: (suspend (AuditProofSnapshot) -> Unit)? = null
    ): VerifiedAuditProof {
        // A competing caller must not clear the first caller's in-flight preparation.
        prepared.claim()
        try {
            currentCoroutineContext().ensureActive()
            val circuit = prepared.publicInputs.circuit
            artifacts.requireEnabled(circuit)
            return if (prover is OnDeviceAuditFieldProver) {
                // Keep speculative decoding out of the gap between preflight and native proving.
                // This does not hold the worker while snapshot/reservation/witness code runs.
                prover.withForegroundProof(circuit) {
                    val attempt = prover.preflight(circuit, prepared.snapshot.artifactHash) {
                        // The solve can queue after the last snapshot/spend check. Recheck the
                        // local deadline without holding the native worker for network I/O.
                        require(prepared.validFor(prepared.snapshot, nowUnix())) { "Audit preparation is stale or expired" }
                    }
                    proveClaimed(prepared, circuit, attempt, reserve, checkSpend)
                }
            } else {
                proveClaimed(prepared, circuit, prover, reserve, checkSpend)
            }
        } finally {
            prepared.close()
        }
    }

    private suspend fun proveClaimed(
        prepared: AuditProofPreparation,
        circuit: AuditFieldCircuit,
        attempt: AuditFieldProver,
        reserve: (suspend (AuditProofSnapshot) -> Unit)?,
        checkSpend: (suspend (AuditProofSnapshot) -> Unit)?
    ): VerifiedAuditProof {
        // File preflight does not reserve notes or export a witness. Refresh after it finishes.
        val initial = fresh(prepared)
        if (reserve != null) {
            reserve(initial)
            fresh(prepared)
        }
        val witness = witnesses.build(prepared)
        witness.use {
            AuditFieldProofRequest.create(prepared, it).use { request ->
                fresh(prepared, checkSpend)
                val response = attempt.prove(request)
                response.requireBinding(request)
                fresh(prepared)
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
                fresh(prepared, checkSpend)
                return VerifiedAuditProof(
                    prepared.snapshot,
                    prepared.intent,
                    prepared.publicInputs,
                    prepared.authorization(),
                    response.proof
                )
            }
        }
    }

    private suspend fun fresh(
        prepared: AuditProofPreparation,
        checkSpend: (suspend (AuditProofSnapshot) -> Unit)? = null
    ): AuditProofSnapshot {
        currentCoroutineContext().ensureActive()
        val snapshot = snapshots.load()
        require(artifacts.snapshot(snapshot.runtime).artifactHash == snapshot.artifactHash && snapshot.artifactHash == artifacts.manifestHash) {
            "Audit verifier artifact changed"
        }
        require(prepared.validFor(snapshot, nowUnix())) { "Audit preparation is stale or expired" }
        if (checkSpend != null) {
            checkSpend(snapshot)
            require(prepared.validFor(snapshot, nowUnix())) { "Audit preparation expired during spend verification" }
        }
        currentCoroutineContext().ensureActive()
        return snapshot
    }
}
