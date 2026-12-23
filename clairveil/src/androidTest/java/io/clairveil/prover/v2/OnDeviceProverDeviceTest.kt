package io.clairveil.prover.v2

import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.proof.v2.AuditFieldCircuit.BATCH_TRANSFER
import io.clairveil.core.proof.v2.AuditFieldCircuit.TRANSFER
import io.clairveil.core.proof.v2.AuditFieldCircuit.WITHDRAW
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.gnark.GnarkAuditProofVerifier
import io.clairveil.prover.v2.gnark.NativeAuditProver
import io.clairveil.support.RealProofFixture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File

/** The optional artifact files belong to the test app; neither the SDK nor its test APK ships a PK. */
class OnDeviceProverDeviceTest {
    @Test fun generateAndVerifyWithNoNetwork(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val requested = args.getString("proofCircuits")
        val expectedProcessBits = args.getString("proofProcessBits")?.let {
            require(it == "32" || it == "64") { "proofProcessBits must be 32 or 64" }
            requireNotNull(requested) { "proofCircuits is required with proofProcessBits" }
            it.toInt()
        }
        assumeNotNull(requested)
        val processBits = if (Process.is64Bit()) 64 else 32
        if (expectedProcessBits != null) {
            assertEquals("Unexpected instrumentation process bitness", expectedProcessBits, processBits)
        }
        val enabled = requireNotNull(requested).split(',').map(AuditFieldCircuit::valueOf).toSet()
        val pin = Bytes32.fromHex(requireNotNull(args.getString("proofManifestSha256")))
        val mode = args.getString("proofMode") ?: "legacy"
        require(mode == "legacy" || mode == "prewarm") { "proofMode must be legacy or prewarm" }
        val runs = (args.getString("proofRuns")?.toInt() ?: if (mode == "prewarm") 1 else 2).also { require(it in 1..8) }
        val waitMs = (args.getString("proofWindowMs")?.toLong() ?: 5_000L).also { require(it in 1L..60_000L) }
        if (mode == "prewarm") {
            assertEquals("The paired prewarm benchmark requires a 64-bit process", 64, processBits)
            require(BATCH_TRANSFER !in enabled) { "Use legacy mode to benchmark batch transfer" }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val dir = instrumentation.targetContext.filesDir.resolve("clairveil-prover-fixture")
        fun file(circuit: AuditFieldCircuit, suffix: String) = dir.resolve("privacy_${circuit.circuitId.replace('-', '_')}_$suffix.bin")
        val fixture = RealProofFixture(
            { name -> instrumentation.context.assets.open(name).bufferedReader().use { it.readText() } },
            dir.resolve("privacy_zk_manifest.json").readBytes(),
            enabled.associateWith { file(it, "vk").readBytes() }
        )
        val prover = OnDeviceAuditFieldProver(fixture.artifacts, pin) { circuit ->
            AuditProvingFiles(file(circuit, "r1cs"), file(circuit, "pk"))
        }
        val delegate = GnarkAuditProofVerifier()
        val vectors = fixture.vectors.cases.associateBy(fixture.vectors::circuit)
        suspend fun prove(circuit: AuditFieldCircuit): ProofTiming {
            val vector = vectors.getValue(circuit)
            var verifyNs = -1L
            val verifier = AuditProofVerifier { kind, vk, inputs, proof ->
                val started = System.nanoTime()
                delegate.verify(kind, vk, inputs, proof).also { verifyNs = System.nanoTime() - started }
            }
            val prepared = fixture.prepared(vector)
            val started = System.nanoTime()
            fixture.session(vector, prover, verifier).prove(prepared)
            val finished = System.nanoTime()
            val phases = NativeAuditProver.lastTimings()
            assertEquals(4, phases.size)
            assertTrue(phases[3] in 0..phases[1])
            assertTrue("Expected native proving and verification timings for $circuit", verifyNs > 0 && phases[2] > 0)
            return ProofTiming(started, finished, verifyNs, phases)
        }
        fun report(key: String, sample: String) {
            Log.i("ClairveilProvingBench", sample)
            instrumentation.sendStatus(2, Bundle().apply { putString(key, sample) })
        }
        try {
            if (mode == "prewarm") {
                comparePrewarm(enabled, prover, runs, waitMs, ::prove) { report("prewarmSample", it) }
                return@runBlocking
            }
            for (circuit in enabled) {
                prover.clearCache()
                repeat(runs) { i ->
                    val proof = prove(circuit)
                    val cache = if (i == 0) "cold" else "warm"
                    proof.assertCache(circuit, warm = i != 0)
                    val hwm = File("/proc/self/status").useLines { rows -> rows.firstOrNull { it.startsWith("VmHWM:") }?.substringAfter(':')?.trim()?.substringBefore(' ') }
                    val sample = "circuit=${circuit.name} run=${i + 1} cache=$cache processBits=$processBits verified=true " +
                        "${proof.phaseMetrics()} " +
                        "pssAfterKiB=${Debug.getPss()} peakRssKiB=$hwm"
                    report("provingSample", sample)
                }
            }
        } finally { prover.clearCache() }
    }

    private suspend fun comparePrewarm(
        circuits: Set<AuditFieldCircuit>,
        prover: OnDeviceAuditFieldProver,
        runs: Int,
        waitMs: Long,
        prove: suspend (AuditFieldCircuit) -> ProofTiming,
        report: (String) -> Unit
    ) = coroutineScope {
        // Prime the runtime and filesystem once. "Cold" refers only to the decoded circuit cache.
        for (circuit in circuits) {
            prover.clearCache()
            prove(circuit).assertCache(circuit, warm = false)
        }
        val scenarios = circuits.map { Scenario(it) }.toMutableList()
        if (TRANSFER in circuits && WITHDRAW in circuits) {
            // The transfer fixture uses the MERGE_NOTES circuit; these two proofs are not linked on-chain.
            scenarios += Scenario(WITHDRAW, predecessor = TRANSFER)
        }
        for (run in 1..runs) {
            for ((index, scenario) in scenarios.withIndex()) {
                val (circuit, predecessor) = scenario
                val order = if ((run + index) % 2 == 0) listOf(true, false) else listOf(false, true)
                for (prewarm in order) {
                    prover.clearCache()
                    val started = System.nanoTime()
                    if (predecessor != null) prove(predecessor).assertCache(predecessor, warm = false)
                    val windowStart = if (predecessor == null) started else System.nanoTime()
                    val readiness = async(start = CoroutineStart.UNDISPATCHED) {
                        delay(waitMs)
                        System.nanoTime()
                    }
                    val preload = if (prewarm) {
                        async(start = CoroutineStart.UNDISPATCHED) {
                            val loadStarted = System.nanoTime()
                            val loaded = prover.warmUp(circuit)
                            val loadFinished = System.nanoTime()
                            assertTrue("Expected prewarm to load $circuit", loaded)
                            loadStarted to loadFinished
                        }
                    } else {
                        null
                    }
                    val ready = readiness.await()
                    // Do not join preload at readiness: any remaining work must count in ready-to-proof latency.
                    val proof = prove(circuit)
                    val (loadStart, loadEnd) = preload?.await() ?: (windowStart to windowStart)
                    proof.assertCache(circuit, warm = prewarm)

                    val scenarioName = if (predecessor == null) "entry" else "switch"
                    val window = if (predecessor == null) "user-entry" else "simulated-block"
                    val arm = if (prewarm) "prewarm" else "cold"
                    report(
                        "scenario=$scenarioName circuit=$circuit run=$run arm=$arm processBits=64 verified=true " +
                            "predecessor=${predecessor ?: "none"} window=$window targetWindowMs=$waitMs " +
                            "predecessorMs=${ms(windowStart - started)} actualWindowMs=${ms(ready - windowStart)} " +
                            "preloadMs=${ms(loadEnd - loadStart)} preloadOverlapMs=${ms((minOf(loadEnd, ready) - loadStart).coerceAtLeast(0))} " +
                            "preloadAfterReadyMs=${ms((loadEnd - maxOf(loadStart, ready)).coerceAtLeast(0))} " +
                            "readyToVerifiedMs=${ms(proof.finished - ready)} windowToVerifiedMs=${ms(proof.finished - windowStart)} " +
                            "endToEndMs=${ms(proof.finished - started)} ${proof.phaseMetrics()}"
                    )
                }
            }
        }
    }

    private data class Scenario(val circuit: AuditFieldCircuit, val predecessor: AuditFieldCircuit? = null)

    private data class ProofTiming(val started: Long, val finished: Long, val verifyNs: Long, val phases: LongArray) {
        fun assertCache(circuit: AuditFieldCircuit, warm: Boolean) {
            if (warm) {
                assertTrue("Expected cached artifacts for $circuit", phases[0] == 0L && phases[1] == 0L)
            } else {
                assertTrue("Expected cold artifact read and decode for $circuit", phases[0] > 0 && phases[1] > 0 && phases[3] > 0)
            }
        }

        fun phaseMetrics(): String = "readMs=${ms(phases[0])} decodeMs=${ms(phases[1])} pkReadMs=${ms(phases[3])} proveMs=${ms(phases[2])} " +
            "verifyMs=${ms(verifyNs)} sessionMs=${ms(finished - started)}"
    }

    private companion object {
        fun ms(nanoseconds: Long): Long = nanoseconds / 1_000_000
    }
}
