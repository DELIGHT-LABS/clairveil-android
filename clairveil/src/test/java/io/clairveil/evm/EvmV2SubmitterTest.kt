package io.clairveil.evm

import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.evm.config.EvmPrivacyDeployment
import io.clairveil.evm.rpc.EvmCall
import io.clairveil.evm.rpc.EvmRpcClient
import io.clairveil.evm.signing.EvmSigner
import io.clairveil.evm.transaction.v2.EvmV2AbiAdapter
import io.clairveil.evm.transaction.v2.EvmV2Submitter
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2OperationPreparer
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.support.V2ProofFixture
import io.clairveil.support.V2SpendFixture
import io.clairveil.support.verified
import kotlinx.coroutines.runBlocking
import org.bouncycastle.crypto.digests.KeccakDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class EvmV2SubmitterTest {
    private class Harness {
        val f = V2ProofFixture()
        val address = "0x" + "31".repeat(20)
        var sender = address
        var chain = 7L
        var signerChain = 7L
        var now = 100L
        var signed = 0
        var sent = 0
        var simulation = byteArrayOf(1)
        var afterSign: suspend () -> Unit = {}
        var malformedReceipt = false
        var wrongAck = false
        var receiptHeight = "0x15"
        val raw = byteArrayOf(7, 8, 9)
        val hash = KeccakDigest(256).let { digest -> digest.update(raw, 0, raw.size); "0x" + Hex.encode(ByteArray(32).also { digest.doFinal(it, 0) }) }
        val deployment = EvmPrivacyDeployment(7, f.runtime.chain, "0x" + "10".repeat(20), "test-v2", AssetId("uclair").toFieldBytes())
        val abi = object : EvmV2AbiAdapter {
            override val abiId = "test-v2"
            override fun encode(verified: VerifiedAuditProof, sender: String): EvmCall = EvmCall(
                deployment.address,
                if (verified.intent.kind == AuditKind.DEPOSIT) requireNotNull(verified.intent.publicAmount).value.toString() else "0",
                byteArrayOf(1, 2, 3, 4)
            )
            override fun validateSimulation(response: ByteArray) { require(response.contentEquals(byteArrayOf(1))) }
            override fun validateReceipt(verified: VerifiedAuditProof, sender: String, call: EvmCall, result: TxResult) { require(!malformedReceipt) }
        }
        val signer = object : EvmSigner {
            override suspend fun address(): String = sender
            override suspend fun chainId(): Long = signerChain
            override suspend fun signTransaction(call: EvmCall): ByteArray { signed++; afterSign(); return raw.copyOf() }
        }
        val rpc = object : EvmRpcClient {
            override suspend fun call(to: String, data: ByteArray, blockTag: String): ByteArray = error("Sender-less simulation is forbidden")
            override suspend fun simulate(from: String, call: EvmCall): ByteArray {
                assertEquals(sender, from); assertEquals(deployment.address, call.to)
                return simulation
            }
            override suspend fun getChainId(): Long = chain
            override suspend fun getBalanceWei(address: String, blockTag: String): BigInteger = error("A withdrawal recipient never pays gas")
            override suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult = error("Acceptance-aware transport required")
            override suspend fun sendRawTransaction(rawTransaction: ByteArray, onAccepted: suspend (String) -> Unit): TxResult {
                sent++; onAccepted(if (wrongAck) "0x" + "ff".repeat(32) else hash)
                return TxResult(hash, 21, JSONObject().put("status", "0x1").put("blockNumber", receiptHeight).put("transactionHash", hash).put("from", sender).put("to", deployment.address).toString())
            }
        }
        val events = mutableListOf<String>()
        val observer = object : PrivacySubmissionObserver {
            override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) { assertEquals(hash, expectedTxHash); events += "attempt" }
            override suspend fun accepted(txHash: String) { assertEquals(hash, txHash); events += "accepted" }
        }
        fun writer(
            queries: ClairveilV2ReadQueries = f.runtime.api,
            snapshots: AuditProofSnapshotSource = AuditProofSnapshotSource { f.snapshot() }
        ) = EvmV2Submitter(deployment, rpc, signer, abi, queries, snapshots, { now })
    }

    @Test
    fun guardedWalletSubmitsFromOneFreshSnapshotPerBoundaryAndBlocksChangesDuringApproval(): Unit = runBlocking {
        for (spendDuringApproval in listOf(false, true)) V2SpendFixture().use { spend ->
            val h = Harness()
            val (p, inputs) = spend.spend(AuditKind.WITHDRAW)
            var loads = 0
            var selectedChecks = 0
            var spent = false
            spend.onSnapshot = { loads++ }
            val reads = object : ClairveilV2ReadQueries by spend.f.runtime.api {
                override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
                    assertEquals(p.intent.nullifiers, nullifiers)
                    selectedChecks++
                    return nullifiers.map { NullifierStatus.fromUsed(it, spent) }
                }
            }
            val handle = ClairveilV2OperationPreparer(
                spend.session,
                reads,
                spend.snapshots,
                ClairveilNoteReservationManager("wallet", ByteArray(32) { 3 }),
                h.writer(reads, spend.snapshots).walletSubmitter(),
                { h.now }
            ).prepareSpend(p, inputs)
            loads = 0; selectedChecks = 0
            h.afterSign = {
                assertEquals(1, loads)
                assertEquals(1, selectedChecks)
                spent = spendDuringApproval
            }

            if (spendDuringApproval) {
                assertThrows(Exception::class.java) { runBlocking { handle.submit(h.observer) } }
                assertEquals(emptyList<String>(), h.events)
            } else {
                assertEquals(h.hash, handle.submit(h.observer).txHash)
                assertEquals(listOf("attempt", "accepted"), h.events)
            }
            assertEquals(2, loads)
            assertEquals(2, selectedChecks)
            assertEquals(if (spendDuringApproval) 0 else 1, h.sent)
        }
    }

    @Test
    fun allFourVerifiedEffectsUseTheSameV2SubmissionAndAcceptanceContract(): Unit = runBlocking {
        for (kind in AuditKind.entries) {
            val h = Harness()
            assertEquals(h.hash, h.writer().submit(h.f.verified(kind), h.observer).txHash)
            assertEquals(1, h.signed); assertEquals(1, h.sent)
            assertEquals(listOf("attempt", "accepted"), h.events)
        }
    }

    @Test
    fun relayerPaysForFinalWithdrawalWithoutAnyRecipientBalanceCheck(): Unit = runBlocking {
        val h = Harness(); h.sender = "0x" + "62".repeat(20)
        assertEquals(h.hash, h.writer().submit(h.f.verified(AuditKind.WITHDRAW), h.observer).txHash)
        assertEquals(1, h.sent)
    }

    @Test
    fun depositPrincipalCannotBeReplacedByTheRelayer(): Unit = runBlocking {
        val h = Harness(); h.sender = "0x" + "62".repeat(20)
        assertThrows(Exception::class.java) { runBlocking { h.writer().submit(h.f.verified(AuditKind.DEPOSIT), h.observer) } }
        assertEquals(0, h.signed); assertEquals(0, h.sent)
    }

    @Test
    fun chainSignerSimulationAndPostApprovalFreshnessFailuresNeverBroadcast(): Unit = runBlocking {
        for (mode in 0..5) {
            val h = Harness(); val proof = h.f.verified(AuditKind.WITHDRAW)
            when (mode) {
                0 -> h.chain = 8
                1 -> h.signerChain = 8
                2 -> h.simulation = ByteArray(32)
                3 -> h.afterSign = { h.sender = "0x" + "63".repeat(20) }
                4 -> h.afterSign = { h.now = proof.intent.expiresAtUnix }
                5 -> h.afterSign = { h.f.runtime.recordIndex = 1 }
            }
            assertThrows(Exception::class.java) { runBlocking { h.writer().submit(proof, h.observer) } }
            assertEquals(0, h.sent); assertEquals(emptyList<String>(), h.events)
        }
    }

    @Test
    fun acknowledgementAndDeploymentSpecificReceiptMustBothMatch(): Unit = runBlocking {
        val mismatch = Harness().apply { receiptHeight = "0x16" }
        assertThrows(Exception::class.java) { runBlocking { mismatch.writer().submit(mismatch.f.verified(AuditKind.WITHDRAW), mismatch.observer) } }
        for (wrongAck in listOf(false, true)) {
            val h = Harness(); h.wrongAck = wrongAck; h.malformedReceipt = !wrongAck
            assertThrows(Exception::class.java) { runBlocking { h.writer().submit(h.f.verified(AuditKind.WITHDRAW), h.observer) } }
            assertEquals(1, h.sent)
            assertEquals(if (wrongAck) listOf("attempt") else listOf("attempt", "accepted"), h.events)
        }
    }
}
