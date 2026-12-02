package io.clairveil.operation.relay

import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.support.RealProofFixture
import kotlinx.coroutines.runBlocking
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AuditWithdrawV2ArtifactTest {
    @Test fun matchesTheGoContractUsingOnlyVerifiedPublicFields(): Unit = runBlocking {
        val f = RealProofFixture()
        val c = f.vectors.cases.single { it.getString("kind") == "WITHDRAW" }
        val verified = f.prepared(c).use { f.session(c).prove(it) }
        val wire = JSONObject(AuditWithdrawV2Artifact.encode(verified, AssetId("uclair"), "clair").decodeToString())
        val msg = wire.getJSONObject("message")
        val source = c.getJSONObject("preparation").getJSONObject("intent")
        assertEquals(setOf("version", "message", "artifact_hash", "public_inputs"), wire.keys().asSequence().toSet())
        assertEquals("audit-withdraw-v2", wire.getString("version"))
        assertArrayEquals(Hex.decode(f.vectors.json.getString("artifact_hash")), Base64.decode(wire.getString("artifact_hash")))
        val fields = wire.getJSONArray("public_inputs")
        val witness = Hex.decode(c.getString("public_witness_hex"))
        assertEquals(23, fields.length())
        for (i in 0 until fields.length()) assertArrayEquals(witness.copyOfRange(12 + i * 32, 44 + i * 32), Base64.decode(fields.getString(i)))
        assertEquals(setOf("amount", "recipient", "root", "nullifier", "proof", "expires_at_unix", "audit"), msg.keys().asSequence().toSet())
        assertEquals(source.getString("public_amount") + "uclair", msg.getString("amount"))
        assertEquals(Bech32.encode("clair", Hex.decode(source.getString("principal_hex"))), msg.getString("recipient"))
        assertEquals(source.getLong("expires_at_unix"), msg.getLong("expires_at_unix"))
        assertArrayEquals(Hex.decode(source.getString("root_hex")), Base64.decode(msg.getString("root")))
        assertArrayEquals(Hex.decode(source.getJSONArray("nullifiers_hex").getString(0)), Base64.decode(msg.getString("nullifier")))
        assertArrayEquals(f.vectors.proof(c), Base64.decode(msg.getString("proof")))
        val audit = msg.getJSONObject("audit")
        assertEquals(setOf("key_id", "epoch", "envelope"), audit.keys().asSequence().toSet())
        assertArrayEquals(verified.audit.keyId.toByteArray(), Base64.decode(audit.getString("key_id")))
        assertEquals(verified.audit.epoch.toString(), audit.get("epoch").toString())
        assertArrayEquals(Hex.decode(c.getJSONObject("preparation").getString("envelope_hex")), Base64.decode(audit.getString("envelope")))
        assertThrows(IllegalArgumentException::class.java) { AuditWithdrawV2Artifact.encode(verified, AssetId("another"), "clair") }
        val deposit = f.vectors.cases.single { it.getString("kind") == "DEPOSIT" }
        val other = f.prepared(deposit).use { f.session(deposit).prove(it) }
        assertThrows(IllegalArgumentException::class.java) { AuditWithdrawV2Artifact.encode(other, AssetId("uclair"), "clair") }
    }
}
