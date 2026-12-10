package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.support.V2ProofFixture
import kotlinx.coroutines.runBlocking
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditProofContractTest {
    @Test
    fun allFourGoCasesMatchPi23OwnerIntentSchemaAndCompleteGnarkWitness(): Unit = runBlocking {
        val f = V2ProofFixture()
        assertEquals("fad307abddd0daa1c880f2e423668f5c58a0e578", f.json.getString("commit"))
        for (kind in AuditKind.entries) f.prepared(kind).use { prepared ->
            val c = f.case(kind)
            val request = c.getJSONObject("request")
            assertEquals(c.getInt("secret_count"), prepared.publicInputs.circuit.secretFieldCount)
            assertEquals(c.getString("schema_sha256"), prepared.publicInputs.circuit.publicInputSchemaSha256)
            assertEquals(List(23) { request.getJSONArray("public_inputs").getString(it) }, prepared.publicInputs.fields.map { Base64.toBase64String(it.toByteArray()) })
            if (kind != AuditKind.DEPOSIT) {
                assertEquals(c.getString("owner_intent"), prepared.ownerIntent().toHex())
            } else {
                assertThrows(Exception::class.java) { prepared.ownerIntent() }
            }
            f.witness(prepared).use { witness ->
                witness.validateFor(prepared)
                assertArrayEquals(Base64.decode(request.getString("witness")), witness.exportBytes())
                AuditFieldProofRequest.create(prepared, witness).use { typed ->
                    val raw = AuditFieldProofJson.encode(typed)
                    val encoded = JSONObject(raw.toString(Charsets.UTF_8)); raw.fill(0)
                    assertEquals(request.keySet(), encoded.keySet())
                    request.keys().forEach { key -> assertEquals(request.get(key).toString(), encoded.get(key).toString()) }
                    AuditFieldProofJson.decode(f.response(kind)).requireBinding(typed)
                }
            }
        }
    }

    @Test
    fun shapeOnlyFixtureAndMalformedWitnessesNeverBecomeValidRequests(): Unit = runBlocking {
        val f = V2ProofFixture()
        f.prepared(AuditKind.DEPOSIT).use { prepared ->
            val valid = Base64.decode(f.case(AuditKind.DEPOSIT).getJSONObject("request").getString("witness"))
            for (offset in listOf(0, 4, 8, 12)) {
                val corrupt = valid.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
                assertThrows(Exception::class.java) { GnarkAuditWitness.fromEncoded(prepared.publicInputs, corrupt) }
            }
            assertThrows(Exception::class.java) { GnarkAuditWitness.fromEncoded(prepared.publicInputs, valid + 0) }
            assertThrows(Exception::class.java) { GnarkAuditWitness.fromEncoded(prepared.publicInputs, byteArrayOf(1)) }
            val noncanonical = valid.copyOf().also { ByteArray(32) { 0xff.toByte() }.copyInto(it, 12 + 23 * 32) }
            assertThrows(Exception::class.java) { GnarkAuditWitness.fromEncoded(prepared.publicInputs, noncanonical) }
            val wrongScalar = valid.copyOf().also { it[12 + 24 * 32 - 1] = (it[12 + 24 * 32 - 1].toInt() xor 1).toByte() }
            val witness = GnarkAuditWitness.fromEncoded(prepared.publicInputs, wrongScalar)
            assertThrows(Exception::class.java) { AuditFieldProofRequest.create(prepared, witness) }
            assertThrows(Exception::class.java) { witness.exportBytes() }
        }
    }

    @Test
    fun responseRejectsDuplicateUnknownTrailingVersionFieldAndBase64Corruption(): Unit = runBlocking {
        val f = V2ProofFixture(); val good = f.response(AuditKind.DEPOSIT)
        val invalid = listOf(
            good + "{}",
            good.replaceFirst("{", "{\"version\":\"v1\","),
            JSONObject(good).put("extra", true).toString(),
            JSONObject(good).put("version", "v2").toString(),
            JSONObject(good).put("proof", "AQ==").toString(),
            JSONObject(good).put("artifact_hash", "00".repeat(32)).toString(),
            JSONObject(good).put("public_inputs", org.json.JSONArray()).toString()
        )
        invalid.forEach { assertThrows(Exception::class.java) { AuditFieldProofJson.decode(it) } }
        f.prepared(AuditKind.DEPOSIT).use { p ->
            AuditFieldProofRequest.create(p, f.witness(p)).use { request ->
                val changed = JSONObject(good).put("artifact_hash", Base64.toBase64String(ByteArray(32) { 9 }))
                assertThrows(Exception::class.java) { AuditFieldProofJson.decode(changed.toString()).requireBinding(request) }
            }
        }
    }

    @Test
    fun artifactManifestAndVkMustMatchIndependentPinsAndDevelopmentOptIn() {
        val f = V2ProofFixture()
        assertEquals(f.json.getString("artifact_hash"), f.artifacts.manifestHash.toHex())
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.load(f.manifest, f.runtime.identity, f.keys) }
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.load(JSONObject(f.manifestJson.toString()).put("development_only", false).toString().encodeToByteArray(), f.runtime.identity, f.keys, true) }
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.load(f.manifest, f.runtime.identity, f.keys - f.keys.keys.first(), true) }
        val corruptKeys = f.keys.toMutableMap().also { it[it.keys.first()] = byteArrayOf(1) }
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.load(f.manifest, f.runtime.identity, corruptKeys, true) }
        for (key in listOf("curve", "schema_version", "active_set_id")) {
            val corrupt = JSONObject(f.manifestJson.toString()).put(key, "invalid").toString().encodeToByteArray()
            assertThrows(Exception::class.java) { AuditVerifierArtifacts.load(corrupt, f.runtime.identity, f.keys, true) }
        }
        val copy = f.artifacts.verifyingKey(f.keys.keys.first()); copy.fill(0)
        assertFalse(f.artifacts.verifyingKey(f.keys.keys.first()).all { it == 0.toByte() })
    }

    @Test
    fun batchOnlyAndNonBatchKeysRetainTheSameCompleteManifestAndIdentity() {
        val f = V2ProofFixture()
        val batch = AuditFieldCircuit.BATCH_TRANSFER
        for (selection in listOf(setOf(batch), AuditFieldCircuit.entries.toSet() - batch)) {
            val keys = selection.associateWith { f.keys.getValue(it).copyOf() }
            val artifacts = AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, keys, allowDevelopmentArtifacts = true)
            assertEquals(selection, artifacts.enabledCircuits)
            assertEquals(f.artifacts.manifestHash, artifacts.manifestHash)
            assertEquals(f.runtime.identity, artifacts.identity)
            keys.values.forEach { it.fill(0) }
            for (circuit in AuditFieldCircuit.entries) {
                if (circuit in selection) {
                    assertArrayEquals(f.keys.getValue(circuit), artifacts.verifyingKey(circuit))
                    val digests = artifacts.provingDigests(circuit)
                    val descriptors = f.manifestJson.getJSONArray("artifacts")
                    assertEquals(descriptors.getJSONObject(3 * circuit.ordinal).getString("sha256"), digests.r1cs)
                    assertEquals(descriptors.getJSONObject(3 * circuit.ordinal + 1).getString("sha256"), digests.provingKey)
                } else {
                    val error = assertThrows(ClairveilException::class.java) { artifacts.verifyingKey(circuit) }
                    assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, error.code)
                }
            }
        }
    }

    @Test
    fun selectionStillValidatesDescriptorsAndIdentityForAbsentKeys() {
        val f = V2ProofFixture()
        val batch = AuditFieldCircuit.BATCH_TRANSFER
        val selected = mapOf(batch to f.keys.getValue(batch))
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, selected) }
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, emptyMap(), true) }
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.loadSelected(f.manifest, f.runtime.identity, mapOf(batch to byteArrayOf(1)), true) }
        val wrongPin = f.runtime.identity.copy(circuits = f.runtime.identity.circuits.reversed())
        assertThrows(Exception::class.java) { AuditVerifierArtifacts.loadSelected(f.manifest, wrongPin, selected, true) }

        // The absent deposit VK still has a pinned descriptor, and all PK/R1CS entries must be present and valid.
        val incomplete = JSONObject(f.manifestJson.toString()).apply { getJSONArray("artifacts").remove(0) }
        val malformedR1cs = JSONObject(f.manifestJson.toString()).apply { getJSONArray("artifacts").getJSONObject(0).put("sha256", "zz".repeat(32)) }
        val wrongAbsentVk = JSONObject(f.manifestJson.toString()).apply { getJSONArray("artifacts").getJSONObject(2).put("sha256", "00".repeat(32)) }
        for (manifest in listOf(incomplete, malformedR1cs, wrongAbsentVk)) {
            assertThrows(Exception::class.java) {
                AuditVerifierArtifacts.loadSelected(manifest.toString().encodeToByteArray(), f.runtime.identity, selected, true)
            }
        }
    }

    @Test
    fun namespaceFreshnessUsesManifestNotConsensusManifestAvailability(): Unit = runBlocking {
        val f = V2ProofFixture()
        f.prepared(AuditKind.WITHDRAW).use { p ->
            assertFalse(p.snapshot.runtime.manifestAvailable)
            assertTrue(p.validFor(f.snapshot(), 100))
            assertFalse(p.validFor(f.snapshot(), p.intent.expiresAtUnix))
            assertFalse(p.validFor(AuditProofSnapshot(p.snapshot.runtime, Bytes32.from(ByteArray(32) { 8 })), 100))
            p.close(); assertFalse(p.validFor(f.snapshot(), 100))
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }
}
