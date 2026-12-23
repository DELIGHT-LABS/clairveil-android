package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.gnark.NativeAuditProver
import io.clairveil.support.RealProofFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File

class RawProvingKeyTest {
    @Test
    fun rawPinsMustBeSeparateFromManifestPins() {
        val artifacts = RealProofFixture().artifacts
        val circuit = AuditFieldCircuit.DEPOSIT
        val compressed = Bytes32.fromHex(artifacts.provingDigests(circuit).provingKey)
        assertThrows(IllegalArgumentException::class.java) {
            OnDeviceAuditFieldProver(artifacts, artifacts.manifestHash, mapOf(circuit to compressed)) { null }
        }
    }

    // Optional conformance run against two unpacked, independently pinned distributions.
    @Test
    fun bothEncodingsVerifyWithTheSameManifest(): Unit = runBlocking {
        val root = System.getenv("CLAIRVEIL_PK_PAIR_DIR")
        assumeNotNull(root)
        val manifestPin = Bytes32.fromHex(requireNotNull(System.getenv("CLAIRVEIL_NATIVE_TEST_MANIFEST_SHA256")))
        val circuits = listOf(AuditFieldCircuit.DEPOSIT, AuditFieldCircuit.WITHDRAW, AuditFieldCircuit.TRANSFER)
        val pins = circuits.associateWith { Bytes32.fromHex(requireNotNull(System.getenv("CLAIRVEIL_RAW_${it.name}_SHA256"))) }
        fun file(dir: String, circuit: AuditFieldCircuit, suffix: String) =
            File(root, "$dir/privacy_${circuit.circuitId.replace('-', '_')}_$suffix.bin")
        val fixture = RealProofFixture(
            manifestOverride = File(root, "compressed/privacy_zk_manifest.json").readBytes(),
            selectedKeys = circuits.associateWith { file("compressed", it, "vk").readBytes() }
        )
        val vectors = fixture.vectors.cases.associateBy(fixture.vectors::circuit)
        val compressed = OnDeviceAuditFieldProver(fixture.artifacts, manifestPin) {
            AuditProvingFiles(file("compressed", it, "r1cs"), file("compressed", it, "pk"))
        }
        fun raw(hashes: Map<AuditFieldCircuit, Bytes32>) = OnDeviceAuditFieldProver(fixture.artifacts, manifestPin, hashes) {
            AuditProvingFiles(file("raw", it, "r1cs"), file("raw", it, "pk.raw"))
        }
        val raw = raw(pins)
        try {
            compressed.clearCache()
            for (circuit in circuits) {
                val vector = vectors.getValue(circuit)
                for (prover in listOf(compressed, raw)) {
                    fixture.session(vector, prover).prove(fixture.prepared(vector))
                    // Switching representation must miss the shared decoded-key cache.
                    val phases = NativeAuditProver.lastTimings()
                    assertTrue(phases.size == 4 && phases[3] in 1..phases[1])
                }
            }
            val deposit = circuits.first()
            assertTrue(raw.warmUp(deposit))
            assertFalse(raw(mapOf(deposit to pins.getValue(AuditFieldCircuit.TRANSFER))).warmUp(deposit))
            val mixed = OnDeviceAuditFieldProver(fixture.artifacts, manifestPin, mapOf(deposit to pins.getValue(deposit))) {
                if (it == deposit) {
                    AuditProvingFiles(file("raw", it, "r1cs"), file("raw", it, "pk.raw"))
                } else {
                    AuditProvingFiles(file("compressed", it, "r1cs"), file("compressed", it, "pk"))
                }
            }
            assertTrue(mixed.warmUp(AuditFieldCircuit.WITHDRAW))
            assertTrue(mixed.warmUp(deposit))
        } finally {
            compressed.clearCache()
        }
    }
}
