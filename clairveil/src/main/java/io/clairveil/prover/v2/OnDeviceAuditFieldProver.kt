package io.clairveil.prover.v2

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.gnark.NativeAuditProver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * BN254 Groth16 proving in this process; no remote fallback. Use with [AuditFieldProofSession]
 * for mandatory local verification and freshness checks. The exact manifest pin must come from a
 * trusted host source: chain identity alone authenticates VKs and schemas, not R1CS/PK bytes.
 *
 * [rawProvingKeyHashes] opts individual circuits into gnark WriteRawTo files. Supply trusted
 * SHA-256 pins from the distribution, never hashes learned from the local files. Omitted circuits
 * use the manifest's compressed keys. A raw key must also reproduce its compressed manifest pin.
 *
 * [filesFor] is called lazily on a background worker for a single enabled circuit per attempt.
 * The host must provide immutable, app-private files; their checksums are checked by the native
 * engine before it decodes and caches them. A cancelled attempt never returns a proof, but an
 * already-running native call finishes before its worker is released.
 */
public class OnDeviceAuditFieldProver(
    private val artifacts: AuditVerifierArtifacts,
    expectedManifestHash: Bytes32,
    rawProvingKeyHashes: Map<AuditFieldCircuit, Bytes32>,
    private val filesFor: (AuditFieldCircuit) -> AuditProvingFiles?
) : AuditFieldProver {
    public constructor(
        artifacts: AuditVerifierArtifacts,
        expectedManifestHash: Bytes32,
        filesFor: (AuditFieldCircuit) -> AuditProvingFiles?
    ) : this(artifacts, expectedManifestHash, emptyMap(), filesFor)

    private val rawPins = rawProvingKeyHashes.mapValues { it.value.toHex() }

    init {
        require(artifacts.manifestHash == expectedManifestHash) { "Audit proving manifest does not match the host pin" }
        for ((circuit, pin) in rawPins) {
            require(circuit in artifacts.enabledCircuits && pin != artifacts.provingDigests(circuit).provingKey) {
                "Expected a distinct raw proving key pin for an enabled circuit"
            }
        }
    }

    /** Checks selection and ABI support without opening files or checking available memory. */
    public suspend fun isAvailable(circuit: AuditFieldCircuit): Boolean {
        currentCoroutineContext().ensureActive()
        if (circuit !in artifacts.enabledCircuits) return false
        return withContext(Dispatchers.IO) { NativeAuditProver.isAvailable(circuit.kind.wireValue) }
    }

    /**
     * Optionally checks and decodes the named circuit's public proving files off the main thread.
     * `true` means the pinned pair was cached; `false` means it could not be warmed or the worker
     * was busy. This never creates a witness or a proof. Call only when the files are already local.
     * A cancellation propagates, but a native decode already running may finish and fill the cache.
     */
    public suspend fun warmUp(circuit: AuditFieldCircuit): Boolean {
        currentCoroutineContext().ensureActive()
        if (circuit !in artifacts.enabledCircuits) return false
        val key = cacheKey(circuit)
        val kind = circuit.kind.wireValue
        return worker.warmUp(
            key,
            prepare = {
                if (!NativeAuditProver.isAvailable(kind)) {
                    null
                } else {
                    try {
                        resolveFiles(circuit)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // The host's optional provider may fail (e.g. while local files are replaced).
                        null
                    }
                }
            },
            load = { files ->
                NativeAuditProver.warmUp(kind, files.r1cs.path, key.r1cs, files.provingKey.path, key.provingKey, key.rawKey)
            }
        )
    }

    /** Releases the process-wide decoded artifact cache after any active native call has finished. */
    public suspend fun clearCache() {
        worker.foreground(null) { worker.run { NativeAuditProver.clearCache() } }
    }

    override suspend fun prove(request: AuditFieldProofRequest): UnverifiedAuditProof =
        withForegroundProof(request.publicInputs.circuit) {
            preflight(request.publicInputs.circuit, request.artifactHash).prove(request)
        }

    internal suspend fun <T> withForegroundProof(circuit: AuditFieldCircuit, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        return worker.foreground(cacheKey(circuit), block)
    }

    /** Resolve files before a session builds its secret witness or reserves user notes. */
    internal suspend fun preflight(
        circuit: AuditFieldCircuit,
        artifactHash: Bytes32,
        checkLocalFreshness: () -> Unit = {}
    ): AuditFieldProver {
        currentCoroutineContext().ensureActive()
        val key = cacheKey(circuit)
        require(artifactHash == artifacts.manifestHash) { "Audit proving manifest does not match preparation" }
        val files = worker.run {
            NativeAuditProver.requireAvailable(circuit.kind.wireValue)
            resolveFiles(circuit) ?: throw unavailableFiles()
        }
        return AuditFieldProver { request ->
            val inputs = request.publicInputs
            require(inputs.circuit == circuit && request.artifactHash == artifactHash) { "Audit proving request changed after preflight" }
            worker.run {
                checkLocalFreshness()
                val publicWitness = GnarkAuditWitness.publicWitnessBytes(inputs)
                val fullWitness = request.exportWitness()
                val proof = try {
                    currentCoroutineContext().ensureActive()
                    NativeAuditProver.prove(
                        circuit.kind.wireValue,
                        files.r1cs.path,
                        key.r1cs,
                        files.provingKey.path,
                        key.provingKey,
                        key.rawKey,
                        publicWitness,
                        fullWitness
                    )
                } finally {
                    fullWitness.fill(0)
                }
                currentCoroutineContext().ensureActive()
                if (proof == null) {
                    throw ClairveilException(ClairveilErrorCode.INVALID_PROVER_RESPONSE, "On-device audit proving failed")
                }
                UnverifiedAuditProof(circuit, artifactHash, inputs.fields, proof)
            }
        }
    }

    private fun cacheKey(circuit: AuditFieldCircuit): AuditProverWorker.CircuitKey {
        val pins = artifacts.provingDigests(circuit)
        return AuditProverWorker.CircuitKey(circuit, pins.r1cs, pins.provingKey, rawPins[circuit])
    }

    private fun resolveFiles(circuit: AuditFieldCircuit): AuditProvingFiles? {
        val provided = filesFor(circuit) ?: return null
        val r1cs = provided.r1cs.absoluteFile
        val key = provided.provingKey.absoluteFile
        if (r1cs == key || !r1cs.isFile || !key.isFile || !r1cs.canRead() || !key.canRead()) return null
        return AuditProvingFiles(r1cs, key)
    }

    private fun unavailableFiles() = ClairveilException(
        ClairveilErrorCode.INVALID_PROVER_RESPONSE,
        "On-device audit proving files are unavailable"
    )

    private companion object {
        // Bound native CPU/memory and artifact preparation across all adapter instances.
        val worker = AuditProverWorker()
    }
}
