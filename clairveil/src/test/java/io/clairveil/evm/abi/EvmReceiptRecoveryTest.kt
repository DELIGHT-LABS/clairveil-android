package io.clairveil.evm.abi

import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Hex
import io.clairveil.core.transaction.TxResult
import io.clairveil.evm.config.EvmPrivacyDeployment
import io.clairveil.evm.rpc.EvmCall
import io.clairveil.prover.v2.VerifiedAuditProof
import io.clairveil.support.RealProofFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class EvmReceiptRecoveryTest {
    private val payer = "0x" + "11".repeat(20)
    private val hash = "0x" + "42".repeat(32)
    private val to = "0x" + "22".repeat(20)
    private val abi = fixtureAdapter("fixture")

    // A different wire protocol: a one-byte opcode, one indexed topic and unpadded event data.
    private fun fixtureAdapter(chainId: String) = object : RecoverableEvmV2AbiAdapter {
        override val abiId = "fixture.opcode"
        override val deployment = EvmPrivacyDeployment(1L, chainId, to, abiId, AssetId("utest").toFieldBytes())
        override fun encode(verified: VerifiedAuditProof, sender: String) = EvmCall(to, "0", byteArrayOf(12) + verified.proof)
        override fun expectedEvent(verified: VerifiedAuditProof, sender: String) =
            EvmPrivacyEvent(listOf("0x" + verified.intent.nullifiers.single().toHex()), "0x0c")
        override fun isWithdrawalCall(input: ByteArray) = input.firstOrNull() == 12.toByte()
        override fun isWithdrawalEvent(event: EvmPrivacyEvent) = event.data == "0x0c"
        override fun validateSimulation(response: ByteArray) = require(response.contentEquals(byteArrayOf(1)))
        override fun validateReceipt(verified: VerifiedAuditProof, sender: String, call: EvmCall, result: TxResult) =
            validateRecoveredReceipt(expectedEvent(verified, sender), sender, result)
        override fun validateRecoveredReceipt(expected: EvmPrivacyEvent, sender: String, result: TxResult) {
            val receipt = JSONObject(requireNotNull(result.rawResponse))
            val logs = receipt.getJSONArray("logs")
            require(logs.length() == 1)
            val log = logs.getJSONObject(0)
            require(log.getString("address") == deployment.address && log.opt("removed") != true)
            require(!log.has("blockNumber") || log.getString("blockNumber") == receipt.getString("blockNumber"))
            val topics = log.getJSONArray("topics")
            require(List(topics.length()) { topics.getString(it) } == expected.topics && log.getString("data") == expected.data)
        }
    }

    @Test fun rawEvmLogsNeedNoDeploymentSpecificWordOrTopicCount() {
        assertEquals("0x", EvmPrivacyEvent(emptyList(), "0x").data)
        assertEquals("0x10", EvmPrivacyEvent(List(4) { hash }, "0x10").data)
        assertThrows(IllegalArgumentException::class.java) { EvmPrivacyEvent(List(5) { hash }, "0x") }
        assertThrows(IllegalArgumentException::class.java) { EvmPrivacyEvent(listOf("0x00"), "0x") }
        assertThrows(IllegalArgumentException::class.java) { EvmPrivacyEvent(emptyList(), "0xf") }
    }

    private fun mined(ok: Boolean, expected: EvmPrivacyEvent? = null): JSONObject {
        val logs = JSONArray()
        if (expected != null) logs.put(JSONObject().put("address", to).put("topics", JSONArray(expected.topics)).put("data", expected.data))
        return JSONObject().put("transactionHash", hash).put("to", to).put("from", payer).put("blockNumber", "0x2a")
            .put("status", if (ok) "0x1" else "0x0").put("logs", logs)
    }

    @Test fun missingMismatchAndLegacyEvidenceAreNotConfirmed(): Unit = runBlocking {
        assertNull(abi.inspectReceipt(hash, payer, null, null))
        val failed = requireNotNull(abi.inspectReceipt(hash, payer, null, mined(false)))
        assertEquals(EvmPrivacyReceipt.Status.REVERTED, failed.status)
        assertEquals(hash, failed.directRevert!!.txHash)
        assertEquals(EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED, abi.inspectReceipt(hash, payer, null, mined(true))!!.status)
        assertNull(abi.recoverDirectSubmission(hash, payer, null, null) { mined(false).put("from", to) })
        val result = TxResult(hash, 42, mined(false).toString())
        assertNotNull(abi.recoverDirectSubmission(hash, payer, null, result) { error("Unexpected lookup") }?.directRevert)
        assertNull(abi.recoverDirectSubmission(hash, payer, null, TxResult(hash, 41, mined(false).toString())) { null })
        assertThrows(CancellationException::class.java) { runBlocking { abi.recoverDirectSubmission(hash, payer, null, null) { throw CancellationException() } } }
    }

    @Test fun adapterFailureKeepsMinedPaymentUnverifiedWithoutSwallowingCancellation() {
        val event = EvmPrivacyEvent(emptyList(), "0x")
        fun failing(problem: RuntimeException) = object : RecoverableEvmV2AbiAdapter by abi {
            override fun validateRecoveredReceipt(expected: EvmPrivacyEvent, sender: String, result: TxResult): Unit = throw problem
        }
        assertEquals(EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED, failing(IllegalStateException()).inspectReceipt(hash, payer, event, mined(true))!!.status)
        assertThrows(CancellationException::class.java) { failing(CancellationException()).inspectReceipt(hash, payer, event, mined(true)) }
    }

    @Test fun onlyTheApprovedFinalCalldataAndVerifiedWithdrawalEventCanConfirmARelay(): Unit = runBlocking {
        val f = RealProofFixture()
        val network = fixtureAdapter(f.runtime.trust.chainId)
        val c = f.vectors.cases.single { it.getString("kind") == "WITHDRAW" }
        val proof = f.prepared(c).use { f.session(c).prove(it) }
        val data = network.encode(proof, payer).data
        val event = network.expectedEvent(proof, payer)
        val digest = network.withdrawalCallDigest(proof, payer)
        fun inspect(receipt: JSONObject?, input: ByteArray?) = network.inspectRelayedWithdrawalReceipt(hash, payer, event, digest, receipt, input)
        assertNull(inspect(null, data))
        assertNull(inspect(mined(true, event), null))
        assertEquals(EvmPrivacyReceipt.Status.CONFIRMED, inspect(mined(true, event), data)!!.status)
        assertEquals(EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED, inspect(mined(true), data)!!.status)
        val unrelated = EvmPrivacyEvent(event.topics, "0xee")
        assertEquals(
            EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED,
            network.inspectRelayedWithdrawalReceipt(hash, payer, unrelated, digest, mined(true, unrelated), data)!!.status
        )
        assertNull(inspect(mined(false), data)!!.directRevert)
        assertThrows(IllegalArgumentException::class.java) { inspect(mined(true, event), data.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }) }
        assertThrows(IllegalArgumentException::class.java) { inspect(mined(true, event), Hex.decode("0badcafe")) }
        assertThrows(IllegalArgumentException::class.java) { inspect(mined(true, event).put("transactionHash", "0x" + "91".repeat(32)), data) }
        val conflicting = mined(true, event)
        conflicting.getJSONArray("logs").getJSONObject(0).put("blockNumber", "0x2b")
        assertEquals(EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED, inspect(conflicting, data)!!.status)
    }
}
