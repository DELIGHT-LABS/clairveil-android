package io.clairveil.sample.maroo

import io.clairveil.core.encoding.Hex
import io.clairveil.core.runtime.AuditCircuitIdentity
import io.clairveil.evm.abi.EvmPrivacyEvent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class MarooReceiptRecoveryTest {
    private val sender = "0x" + "31".repeat(20)

    @Test fun localProfileRequiresAnExplicitAdapter() {
        if (sampleMarooAdapter == null) {
            assertThrows(IllegalStateException::class.java) { MarooDeployments.requireAdapter() }
        } else {
            assertEquals(MarooDeployments.TESTNET_CHAIN, MarooDeployments.testnet.deployment.privacyChainId)
        }
    }

    @Test fun recoveryChecksSavedEventAfterRestartAndHandlesOlderRows() {
        org.junit.Assume.assumeTrue("Requires the Maroo adapter", MarooDeployments.available)
        val abi = MarooDeployments.testnet
        val hash = "0x" + "ab".repeat(32)
        val payer = "0x" + sender.drop(2).lowercase().padStart(64, '0')
        val expected = EvmPrivacyEvent(listOf("0xe94fdc798d990ba081f57f5497bc5502379cc0db08b512c87d808678e51787c2", payer, payer), "0x" + "00".repeat(32)).toJournalEntry()
        val event = JSONObject(expected.toString()).put("address", abi.deployment.address)
        val receipt = JSONObject().put("status", "0x1").put("transactionHash", hash)
            .put("from", sender).put("to", abi.deployment.address).put("blockNumber", "0x2a")
            .put("logs", JSONArray().put(event))
        fun classify() = abi.classifyReceipt(hash, sender, expected, receipt)
        assertEquals(hash, classify().hash)
        assertEquals(42L, classify().height)
        assertEquals("confirmed", classify().journalStatus)
        assertEquals("included_unverified", abi.classifyReceipt(hash, sender, null, receipt).journalStatus)
        event.put("removed", true)
        assertEquals("included_unverified", classify().journalStatus)
        event.put("removed", false).put("data", "0x")
        assertEquals("included_unverified", classify().journalStatus)
        receipt.put("logs", JSONArray())
        assertEquals("included_unverified", classify().journalStatus)
        receipt.put("status", "0x0")
        assertEquals("failed_on_chain", classify().journalStatus)
        for (key in listOf("from", "to", "transactionHash", "blockNumber", "status")) {
            val old = receipt.getString(key)
            receipt.put(key, if (key == "blockNumber") "0x0" else "0xf")
            assertThrows(RuntimeException::class.java) { classify() }
            receipt.put(key, old)
        }
    }

    @Test fun pinsMatchRecordedConsensus() {
        val pins = AuditCircuitIdentity.encode(MarooTestnet.trust.circuitIdentity)
        assertEquals(CONSENSUS_ID_SHA256, Hex.encode(MessageDigest.getInstance("SHA-256").digest(pins)))
        assertEquals(22614557L, MarooTestnet.trust.initialHeight)
    }

    @Test fun importingAnotherSetupStopsAtThePinnedIdentity() {
        val identity = MarooTestnet.trust.circuitIdentity
        val circuits = JSONArray()
        val keys = JSONObject()
        for (c in identity.circuits) {
            circuits.put(
                JSONObject().put("circuit_id", c.circuitId)
                    .put("public_input_schema_sha256", c.publicInputSchemaSha256).put("verifying_key_sha256", "11".repeat(32))
            )
            keys.put(c.circuitId, "AQ==")
        }
        val other = JSONObject().put("schema_version", identity.schemaVersion).put("circuit_set_id", identity.circuitSetId)
            .put("curve", identity.curve).put("circuits", circuits)
        val manifest = JSONObject().put("schema_version", "v2").put("curve", identity.curve).put("development_only", true)
            .put("active_set_id", identity.circuitSetId).put("artifacts", JSONArray()).put("circuit_set_identity", other)
        val profile = JSONObject().put("schema_version", "clairveil.sample.maroo.simulation.v1").put("sender", sender)
            .put("amount_atokrw", "1").put("prover_origin", "https://prover.example").put("verifying_keys", keys)
            .put("manifest_base64", org.bouncycastle.util.encoders.Base64.toBase64String(manifest.toString().encodeToByteArray()))
        val rejected = assertThrows(IllegalArgumentException::class.java) {
            MarooTestnet.SimulationProfile.parse(profile.toString().encodeToByteArray())
        }
        assertTrue(rejected.message.orEmpty().contains("trusted circuit identity"))
    }

    private companion object {
        const val CONSENSUS_ID_SHA256 = "eb58020ebc1df1be81649528dffd8302d9c8d16a6b8af704de23a1bea641cb18"
    }
}
