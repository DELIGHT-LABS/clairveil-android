package io.clairveil.testing

import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.prover.v2.AuditProofVerifier
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.nio.ByteBuffer

/** Shared JVM/device contract against actual proofs from the tagged upstream circuits, not stubs. */
internal class RealAuditProofVectors(raw: String) {
    val json = JSONObject(raw)
    val cases: List<JSONObject> = json.getJSONArray("cases").let { a -> List(a.length()) { a.getJSONObject(it) } }
    fun key(c: JSONObject): ByteArray = Hex.decode(c.getString("verifying_key_hex"))
    fun public(c: JSONObject): ByteArray = Hex.decode(c.getString("public_witness_hex"))
    fun proof(c: JSONObject): ByteArray = Hex.decode(c.getString("proof_hex"))
    fun circuit(c: JSONObject): AuditFieldCircuit = AuditFieldCircuit.entries.single { it.circuitId == c.getString("circuit_id") }

    suspend fun valid(verifier: AuditProofVerifier) {
        check(cases.size == 4)
        cases.forEach { c ->
            check(circuit(c).publicInputSchemaSha256 == c.getString("schema_sha256"))
            assertTrue("Actual ${c.getString("kind")} proof rejected", verifier.verify(circuit(c), key(c), public(c), proof(c)))
        }
    }

    suspend fun changedPublicInputs(verifier: AuditProofVerifier) {
        cases.forEach { c ->
            repeat(23) { field ->
                val changed = public(c)
                changed[12 + (field + 1) * 32 - 1] = (changed[12 + (field + 1) * 32 - 1].toInt() xor 1).toByte()
                assertFalse("Changed PI$field accepted", verifier.verify(circuit(c), key(c), changed, proof(c)))
            }
        }
    }

    suspend fun differentKeysAndOnCurvePoints(verifier: AuditProofVerifier) {
        cases.forEachIndexed { index, c ->
            val other = cases[(index + 1) % cases.size]
            assertFalse(verifier.verify(circuit(c), key(other), public(c), proof(c)))
            for ((start, end) in listOf(0 to 32, 32 to 96, 96 to 128)) {
                val changed = proof(c)
                proof(other).copyInto(changed, start, start, end)
                assertFalse("A valid curve point from another proof was accepted", verifier.verify(circuit(c), key(c), public(c), changed))
            }
            val changedKey = key(c)
            key(other).copyInto(changedKey, 0, 0, 32)
            assertFalse(verifier.verify(circuit(c), changedKey, public(c), proof(c)))
        }
    }

    suspend fun malformedFrames(verifier: AuditProofVerifier) {
        val c = cases[0]
        for (offset in listOf(288, 1060, 1064)) {
            val changed = key(c)
            ByteBuffer.wrap(changed).putInt(offset, -1)
            assertFalse(verifier.verify(circuit(c), changed, public(c), proof(c)))
        }
        for (offset in listOf(0, 4, 8)) {
            val changed = public(c)
            ByteBuffer.wrap(changed).putInt(offset, -1)
            assertFalse(verifier.verify(circuit(c), key(c), changed, proof(c)))
        }
        val changed = proof(c)
        ByteBuffer.wrap(changed).putInt(128, 1)
        assertFalse(verifier.verify(circuit(c), key(c), public(c), changed))
        assertFalse(verifier.verify(circuit(c), key(c), public(c), proof(c) + byteArrayOf(0)))
        assertFalse(verifier.verify(circuit(c), key(c) + byteArrayOf(0), public(c), proof(c)))
        assertFalse(verifier.verify(circuit(c), key(c), public(c) + byteArrayOf(0), proof(c)))
        assertFalse(verifier.verify(circuit(c), ByteArray(0), ByteArray(0), ByteArray(0)))
        val infinity = ByteArray(164).also { b -> listOf(0, 32, 96, 132).forEach { b[it] = 0x40 } }
        assertFalse("Framing-only infinity fixture was accepted as a proof", verifier.verify(circuit(c), key(c), public(c), infinity))
    }
}
