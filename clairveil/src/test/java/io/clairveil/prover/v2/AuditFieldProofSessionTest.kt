package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.ProverHttpTransport
import io.clairveil.support.V2ProofFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditFieldProofSessionTest {
    @Test
    fun absentCircuitNeverBuildsAWitnessReservesOrContactsTheRemoteProver(): Unit = runBlocking {
        val f = V2ProofFixture()
        val batch = AuditFieldCircuit.BATCH_TRANSFER
        val selected = AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, mapOf(batch to f.keys.getValue(batch)), true)
        val prepared = f.prepared(AuditKind.TRANSFER)
        val transport = object : ProverHttpTransport {
            override suspend fun getJson(url: String, headers: Map<String, String>, timeoutMillis: Long, acceptedStatusCodes: Set<Int>): String =
                error("No readiness request should be sent")
            override suspend fun postJsonBytes(url: String, body: ByteArray, headers: Map<String, String>, timeoutMillis: Long): String =
                error("No witness should leave the device")
        }
        val session = AuditFieldProofSession(
            HttpAuditFieldProver("https://prover.example.invalid", transport),
            AuditWitnessProvider { error("No witness should be built") },
            AuditProofSnapshotSource { error("Disabled circuits should not load snapshots") },
            selected,
            AuditProofVerifier { _, _, _, _ -> error("No proof should be verified") },
            { 100 }
        )
        val error = assertThrows(ClairveilException::class.java) {
            runBlocking { session.prove(prepared) { error("No notes should be reserved") } }
        }
        assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, error.code)
        assertThrows(IllegalStateException::class.java) { prepared.exportWitnessScalar() }
    }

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
            var verifierCalls = 0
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
                AuditProofVerifier { _, _, _, _ -> verifierCalls++; true },
                { now }
            )
            val error = assertThrows(IllegalArgumentException::class.java) { runBlocking { session.prove(p) } }
            assertEquals(if (mode == 1) "Audit verifier artifact changed" else "Audit preparation is stale or expired", error.message)
            assertTrue(called)
            assertEquals(0, verifierCalls)
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun rotationHaltOrExpiryDuringWitnessSigningPreventsSendingAnyRequest(): Unit = runBlocking {
        for (mode in 0..2) {
            val f = V2ProofFixture()
            val p = f.prepared(AuditKind.DEPOSIT)
            var now = 100L
            var requests = 0
            var witness: GnarkAuditWitness? = null
            val session = AuditFieldProofSession(
                AuditFieldProver { requests++; error("Stale witness must not be transmitted") },
                AuditWitnessProvider {
                    f.witness(it).also { w ->
                        witness = w
                        when (mode) {
                            0 -> f.runtime.recordIndex = 1
                            1 -> f.halt()
                            2 -> now = p.intent.expiresAtUnix
                        }
                    }
                },
                AuditProofSnapshotSource { f.snapshot() },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ -> error("No proof exists") },
                { now }
            )
            val error = assertThrows(IllegalArgumentException::class.java) { runBlocking { session.prove(p) } }
            assertEquals("Audit preparation is stale or expired", error.message)
            assertEquals(0, requests)
            assertThrows(Exception::class.java) { witness!!.exportBytes() }
        }
    }

    @Test
    fun rotationHaltOrExpiryDuringLocalVerificationStillInvalidatesTheResult(): Unit = runBlocking {
        for (mode in 0..2) {
            val f = V2ProofFixture()
            val p = f.prepared(AuditKind.DEPOSIT)
            var now = 100L
            var verifierCalls = 0
            val session = AuditFieldProofSession(
                AuditFieldProver { AuditFieldProofJson.decode(f.response(AuditKind.DEPOSIT)) },
                AuditWitnessProvider { f.witness(it) },
                AuditProofSnapshotSource { f.snapshot() },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ ->
                    verifierCalls++
                    when (mode) {
                        0 -> f.runtime.recordIndex = 1
                        1 -> f.halt()
                        2 -> now = p.intent.expiresAtUnix
                    }
                    true
                },
                { now }
            )
            val error = assertThrows(IllegalArgumentException::class.java) { runBlocking { session.prove(p) } }
            assertEquals("Audit preparation is stale or expired", error.message)
            assertEquals(1, verifierCalls)
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun failedOrStaleReservationHookCannotBuildOrExportAWitness(): Unit = runBlocking {
        for (rotate in listOf(false, true)) {
            val f = V2ProofFixture()
            val p = f.prepared(AuditKind.WITHDRAW)
            var witnessCalls = 0
            var proverCalls = 0
            val session = AuditFieldProofSession(
                AuditFieldProver { proverCalls++; AuditFieldProofJson.decode(f.response(AuditKind.WITHDRAW)) },
                AuditWitnessProvider { witnessCalls++; f.witness(it) },
                AuditProofSnapshotSource { f.snapshot() },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ -> error("No proof exists") },
                { 100 }
            )
            val error = assertThrows(Exception::class.java) {
                runBlocking {
                    session.prove(p) {
                        if (rotate) f.runtime.recordIndex = 1 else throw CancellationException("Reservation cancelled")
                    }
                }
            }
            if (rotate) {
                assertTrue(error is IllegalArgumentException)
                assertEquals("Audit preparation is stale or expired", error.message)
            } else {
                assertTrue(error is CancellationException)
                assertEquals("Reservation cancelled", error.message)
            }
            assertEquals(0, witnessCalls)
            assertEquals(0, proverCalls)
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

    private fun V2ProofFixture.halt() {
        runtime.scheduleOverride = org.json.JSONObject(runtime.record().getJSONObject("schedule").toString())
            .put("halted", true).toString()
    }
}
