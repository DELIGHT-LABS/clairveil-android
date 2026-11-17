package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.support.V2ProofFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AuditFieldProofSessionTest {
    @Test
    fun localVerificationIsMandatoryAndSuccessReturnsOnlyPublicBoundEffects(): Unit = runBlocking {
        val f = V2ProofFixture()
        val p = f.prepared(AuditKind.TRANSFER)
        var checks = 0
        var witness: GnarkAuditWitness? = null
        val session = AuditFieldProofSession(
            AuditFieldProver { AuditFieldProofJson.decode(f.response(AuditKind.TRANSFER)) },
            AuditWitnessProvider { f.witness(it).also { w -> witness = w } },
            AuditProofSnapshotSource { f.snapshot() },
            f.artifacts,
            // Fixture-only stub. Its canonical infinity proof must NEVER be called a real Groth16 success.
            AuditProofVerifier { circuit, key, publicWitness, _ ->
                checks++; assertEquals(p.publicInputs.circuit, circuit)
                org.junit.Assert.assertArrayEquals(f.artifacts.verifyingKey(circuit), key)
                org.junit.Assert.assertArrayEquals(GnarkAuditWitness.publicWitnessBytes(p.publicInputs), publicWitness)
                true
            },
            { 100 }
        )
        val verified = session.prove(p)
        assertEquals(1, checks)
        assertEquals(p.publicInputs.fields, verified.publicInputs.fields)
        assertEquals(p.intent.outputs.map { it.commitment }, verified.intent.outputs.map { it.commitment })
        assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        assertThrows(Exception::class.java) { witness!!.exportBytes() }
        assertThrows(Exception::class.java) { runBlocking { session.prove(p) } }
    }

    @Test
    fun falseVerifierTransportFailureAndCancellationAlwaysClearSecrets(): Unit = runBlocking {
        val f = V2ProofFixture()
        for (mode in 0..2) {
            val p = f.prepared(AuditKind.DEPOSIT)
            var witness: GnarkAuditWitness? = null
            val session = AuditFieldProofSession(
                AuditFieldProver {
                    if (mode == 1) error("offline")
                    if (mode == 2) throw CancellationException("cancelled")
                    AuditFieldProofJson.decode(f.response(AuditKind.DEPOSIT))
                },
                AuditWitnessProvider { f.witness(it).also { w -> witness = w } },
                AuditProofSnapshotSource { f.snapshot() },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ -> false },
                { 100 }
            )
            assertThrows(Exception::class.java) { runBlocking { session.prove(p) } }
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
            assertThrows(Exception::class.java) { witness!!.exportBytes() }
        }
    }

    @Test
    fun keyRotationManifestChangeHaltOrExpiryAfterProvingPreventsVerification(): Unit = runBlocking {
        val f = V2ProofFixture()
        for (mode in 0..3) {
            f.runtime.recordIndex = 0; f.runtime.scheduleOverride = null
            val p = f.prepared(AuditKind.WITHDRAW)
            var now = 100L; var called = false
            val session = AuditFieldProofSession(
                AuditFieldProver {
                    called = true
                    if (mode == 0) f.runtime.recordIndex = 1
                    if (mode == 2) f.runtime.scheduleOverride = org.json.JSONObject(f.runtime.record().getJSONObject("schedule").toString()).put("halted", true).toString()
                    if (mode == 3) now = p.intent.expiresAtUnix
                    AuditFieldProofJson.decode(f.response(AuditKind.WITHDRAW))
                },
                AuditWitnessProvider { f.witness(it) },
                AuditProofSnapshotSource {
                    f.snapshot().let { if (mode == 1 && called) AuditProofSnapshot(it.runtime, Bytes32.from(ByteArray(32) { 9 })) else it }
                },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ -> error("Stale response cannot reach verification") },
                { now }
            )
            assertThrows(Exception::class.java) { runBlocking { session.prove(p) } }
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun expiryDuringWitnessSigningPreventsSendingAnyRequest(): Unit = runBlocking {
        val f = V2ProofFixture()
        val p = f.prepared(AuditKind.DEPOSIT)
        var now = 100L
        var witness: GnarkAuditWitness? = null
        val session = AuditFieldProofSession(
            AuditFieldProver { error("Expired witness must not be transmitted") },
            AuditWitnessProvider { f.witness(it).also { w -> witness = w; now = p.intent.expiresAtUnix } },
            AuditProofSnapshotSource { f.snapshot() },
            f.artifacts,
            AuditProofVerifier { _, _, _, _ -> error("No proof exists") },
            { now }
        )
        assertThrows(Exception::class.java) { runBlocking { session.prove(p) } }
        assertThrows(Exception::class.java) { witness!!.exportBytes() }
    }

    @Test
    fun rotationDuringLocalVerificationStillInvalidatesTheResult(): Unit = runBlocking {
        val f = V2ProofFixture()
        val p = f.prepared(AuditKind.DEPOSIT)
        val session = AuditFieldProofSession(
            AuditFieldProver { AuditFieldProofJson.decode(f.response(AuditKind.DEPOSIT)) },
            AuditWitnessProvider { f.witness(it) },
            AuditProofSnapshotSource { f.snapshot() },
            f.artifacts,
            AuditProofVerifier { _, _, _, _ -> f.runtime.recordIndex = 1; true },
            { 100 }
        )
        assertThrows(Exception::class.java) { runBlocking { session.prove(p) } }
        assertThrows(Exception::class.java) { p.exportWitnessScalar() }
    }

    @Test
    fun failedOrStaleReservationHookCannotBuildOrExportAWitness(): Unit = runBlocking {
        for (rotate in listOf(false, true)) {
            val f = V2ProofFixture()
            val p = f.prepared(AuditKind.WITHDRAW)
            val session = AuditFieldProofSession(
                AuditFieldProver { error("No witness may reach the prover") },
                AuditWitnessProvider { error("Reservation preflight must finish on the same namespace") },
                AuditProofSnapshotSource { f.snapshot() },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ -> error("No proof exists") },
                { 100 }
            )
            assertThrows(Exception::class.java) {
                runBlocking {
                    session.prove(p) {
                        if (rotate) f.runtime.recordIndex = 1 else throw CancellationException("Reservation cancelled")
                    }
                }
            }
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun competingAttemptCannotClearTheFirstAttemptsSecrets(): Unit = runBlocking {
        val f = V2ProofFixture()
        val p = f.prepared(AuditKind.DEPOSIT)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val session = AuditFieldProofSession(
            AuditFieldProver { entered.complete(Unit); resume.await(); AuditFieldProofJson.decode(f.response(AuditKind.DEPOSIT)) },
            AuditWitnessProvider { f.witness(it) },
            AuditProofSnapshotSource { f.snapshot() },
            f.artifacts,
            AuditProofVerifier { _, _, _, _ -> true },
            { 100 }
        )
        val first = async { session.prove(p) }
        entered.await()
        assertThrows(Exception::class.java) { runBlocking { session.prove(p) } }
        p.requireOpen()
        resume.complete(Unit)
        first.await().requireFresh(f.snapshot(), 100)
        assertThrows(Exception::class.java) { p.exportWitnessScalar() }
    }
}
