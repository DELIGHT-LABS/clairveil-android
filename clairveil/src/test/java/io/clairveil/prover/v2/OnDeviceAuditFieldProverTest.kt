package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.support.V2ProofFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicLong

class OnDeviceAuditFieldProverTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun manifestPinCoversProvingDigestsTheChainDoesNotAuthenticate() {
        val f = V2ProofFixture()
        val altered = JSONObject(f.manifestJson.toString()).apply {
            getJSONArray("artifacts").getJSONObject(1).put("sha256", "00".repeat(32))
        }.toString().encodeToByteArray()
        val selected = AuditVerifierArtifacts.loadSelected(altered, f.runtime.identity, mapOf(AuditFieldCircuit.DEPOSIT to f.keys.getValue(AuditFieldCircuit.DEPOSIT)), true)
        assertEquals(f.artifacts.identity, selected.identity)
        assertThrows(IllegalArgumentException::class.java) {
            OnDeviceAuditFieldProver(selected, f.artifacts.manifestHash) { error("Do not look up files for an unpinned manifest") }
        }
    }

    @Test
    fun warmUpLooksUpOnlyTheNamedAvailableCircuitAndSkipsMissingFiles(): Unit = runBlocking {
        val f = V2ProofFixture()
        val deposit = AuditFieldCircuit.DEPOSIT
        val selected = AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, mapOf(deposit to f.keys.getValue(deposit)), true)
        val lookups = mutableListOf<AuditFieldCircuit>()
        val local = OnDeviceAuditFieldProver(selected, selected.manifestHash) { circuit -> lookups += circuit; null }
        val supported = local.isAvailable(deposit)
        assertFalse(local.warmUp(AuditFieldCircuit.WITHDRAW))
        assertEquals(emptyList<AuditFieldCircuit>(), lookups)
        assertFalse(local.warmUp(deposit))
        assertEquals(if (supported) listOf(deposit) else emptyList(), lookups)
    }

    @Test
    fun readinessDoesNotLookUpFilesAndMissingFilesFailBeforeWitnessOrReservation(): Unit = runBlocking {
        val f = V2ProofFixture()
        val batch = AuditFieldCircuit.BATCH_TRANSFER
        val selected = AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, mapOf(batch to f.keys.getValue(batch)), true)
        val lookups = mutableListOf<AuditFieldCircuit>()
        val local = OnDeviceAuditFieldProver(selected, f.artifacts.manifestHash) { circuit -> lookups += circuit; null }
        assertFalse(local.isAvailable(AuditFieldCircuit.DEPOSIT))
        val nativeAppSupported = local.isAvailable(batch)
        assertEquals(emptyList<AuditFieldCircuit>(), lookups)
        val prepared = f.prepared(AuditKind.BATCH_TRANSFER)
        val session = AuditFieldProofSession(
            local,
            AuditWitnessProvider { error("Do not build a witness without proving files") },
            AuditProofSnapshotSource { f.snapshot() },
            selected,
            AuditProofVerifier { _, _, _, _ -> error("No proof should be verified") },
            { 100 }
        )
        val error = assertThrows(ClairveilException::class.java) {
            runBlocking { session.prove(prepared) { error("Do not reserve notes without proving files") } }
        }
        assertThrows(IllegalStateException::class.java) { prepared.exportWitnessScalar() }
        if (nativeAppSupported) {
            assertEquals(ClairveilErrorCode.INVALID_PROVER_RESPONSE, error.code)
            assertEquals(listOf(batch), lookups)
        } else {
            assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, error.code)
            assertEquals(emptyList<AuditFieldCircuit>(), lookups)
        }
    }

    @Test
    fun localPreflightPrecedesTheSingleInitialRefreshAndRotationAfterReservationStillStopsWitness(): Unit = runBlocking {
        val f = V2ProofFixture()
        val withdraw = AuditFieldCircuit.WITHDRAW
        val artifacts = AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, mapOf(withdraw to f.keys.getValue(withdraw)), true)
        val events = mutableListOf<String>()
        val local = OnDeviceAuditFieldProver(artifacts, artifacts.manifestHash) { circuit ->
            assertEquals(withdraw, circuit)
            events += "files"
            // No native prove must run: mere file presence is sufficient for this boundary test.
            AuditProvingFiles(files.newFile("r1cs"), files.newFile("pk"))
        }
        assumeTrue(local.isAvailable(withdraw))
        val prepared = f.prepared(AuditKind.WITHDRAW)
        val session = AuditFieldProofSession(
            local,
            AuditWitnessProvider { error("Do not build a witness after a runtime rotation") },
            AuditProofSnapshotSource { events += "snapshot"; f.snapshot() },
            artifacts,
            AuditProofVerifier { _, _, _, _ -> error("No proof should be verified") },
            { 100 }
        )
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                session.prove(prepared) {
                    events += "reservation"
                    f.runtime.recordIndex = 1
                }
            }
        }
        assertEquals("Audit preparation is stale or expired", error.message)
        assertEquals(listOf("files", "snapshot", "reservation", "snapshot"), events)
        assertThrows(IllegalStateException::class.java) { prepared.exportWitnessScalar() }
    }

    @Test
    fun aPreparationThatExpiresInTheWorkerQueueNeverStartsNativeProving(): Unit = runBlocking {
        withTimeout(10_000) {
            val f = V2ProofFixture()
            val circuit = AuditFieldCircuit.DEPOSIT
            val emptyArtifacts = AuditProvingFiles(files.newFile("r1cs"), files.newFile("pk"))
            val local = OnDeviceAuditFieldProver(f.artifacts, f.artifacts.manifestHash) { emptyArtifacts }
            assumeTrue(local.isAvailable(circuit))
            val prepared = f.prepared(AuditKind.DEPOSIT)
            val lookupStarted = CompletableDeferred<Unit>()
            val finishLookup = CompletableDeferred<Unit>()
            val blocker = OnDeviceAuditFieldProver(f.artifacts, f.artifacts.manifestHash) {
                lookupStarted.complete(Unit)
                runBlocking { finishLookup.await() }
                emptyArtifacts
            }
            val buildingWitness = CompletableDeferred<Unit>()
            val finishWitness = CompletableDeferred<Unit>()
            val freshnessChecked = CompletableDeferred<Unit>()
            val now = AtomicLong(100)
            var clockReads = 0
            val session = AuditFieldProofSession(
                local,
                AuditWitnessProvider { buildingWitness.complete(Unit); finishWitness.await(); f.witness(it) },
                AuditProofSnapshotSource { f.snapshot() },
                f.artifacts,
                AuditProofVerifier { _, _, _, _ -> error("No proof should be verified") },
                { now.get().also { if (++clockReads == 2) freshnessChecked.complete(Unit) } }
            )
            val proof = async { runCatching { session.prove(prepared) } }
            buildingWitness.await()
            val other = async { blocker.withForegroundProof(circuit) { blocker.preflight(circuit, f.artifacts.manifestHash) } }
            try {
                lookupStarted.await()
                finishWitness.complete(Unit)
                freshnessChecked.await()
                now.set(prepared.intent.expiresAtUnix)
            } finally {
                finishLookup.complete(Unit)
            }
            other.await()
            val failure = proof.await().exceptionOrNull()
            assertEquals(IllegalArgumentException::class.java, failure?.javaClass)
            assertEquals("Audit preparation is stale or expired", failure?.message)
            assertThrows(IllegalStateException::class.java) { prepared.exportWitnessScalar() }
        }
    }
}
