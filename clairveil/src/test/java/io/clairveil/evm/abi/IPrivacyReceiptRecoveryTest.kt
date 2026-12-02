package io.clairveil.evm.abi

import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Hex
import io.clairveil.core.transaction.TxResult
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

class IPrivacyReceiptRecoveryTest {
    private val payer = "0x" + "11".repeat(20)
    private val hash = "0x" + "42".repeat(32)
    private val to = "0x" + "22".repeat(20)
    private val abi = IPrivacyV2Abi(1, "fixture", to, AssetId("uclair"))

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

    @Test fun onlyTheApprovedFinalCalldataAndVerifiedWithdrawalEventCanConfirmARelay(): Unit = runBlocking {
        val f = RealProofFixture()
        val network = IPrivacyV2Abi(1, f.runtime.trust.chainId, to, AssetId("uclair"))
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
        assertNull(inspect(mined(false), data)!!.directRevert)
        assertThrows(IllegalArgumentException::class.java) { inspect(mined(true, event), data.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }) }
        assertThrows(IllegalArgumentException::class.java) { inspect(mined(true, event), Hex.decode("27d9a888")) }
        assertThrows(IllegalArgumentException::class.java) { inspect(mined(true, event).put("transactionHash", "0x" + "91".repeat(32)), data) }
        val conflicting = mined(true, event)
        conflicting.getJSONArray("logs").getJSONObject(0).put("blockNumber", "0x2b")
        assertEquals(EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED, inspect(conflicting, data)!!.status)
    }
}
