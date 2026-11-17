package io.clairveil.support

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.prover.v2.AuditFieldProofJson
import io.clairveil.prover.v2.AuditFieldProofSession
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.AuditProofVerifier
import io.clairveil.prover.v2.AuditWitnessProvider
import io.clairveil.prover.v2.VerifiedAuditProof

/** Test-only verification stub; frozen fixture frames are not valid Groth16 proofs. */
internal suspend fun V2ProofFixture.verified(kind: AuditKind): VerifiedAuditProof = AuditFieldProofSession(
    AuditFieldProver { AuditFieldProofJson.decode(response(kind)) },
    AuditWitnessProvider { witness(it) },
    AuditProofSnapshotSource { snapshot() },
    artifacts,
    AuditProofVerifier { _, _, _, _ -> true },
    { 100 }
).prove(prepared(kind))
