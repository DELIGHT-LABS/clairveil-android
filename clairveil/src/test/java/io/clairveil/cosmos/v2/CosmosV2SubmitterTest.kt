package io.clairveil.cosmos.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.query.PrivacyBlockSource
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.types.Bytes32
import io.clairveil.cosmos.account.CosmosAccountInfo
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.query.ClairveilCosmosApi
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.cosmos.transaction.CosmosTxResult
import io.clairveil.cosmos.transaction.v2.CosmosV2Submitter
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2OperationPreparer
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.support.V2ProofFixture
import io.clairveil.support.V2SpendFixture
import io.clairveil.support.verified
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CosmosV2SubmitterTest {
    private class Harness {
        val f = V2ProofFixture()
        var now = 100L
        var address = Bech32.encode("clair", ByteArray(20) { 0x62 })
        var signed = 0
        var broadcasts = 0
        var queries = 0
        var blockReads = 0
        var block: PrivacyBlockId? = null
        var afterSign: suspend () -> Unit = {}
        var evidence: (List<Bytes32>) -> List<NullifierStatus> = { it.map(NullifierStatus::verifiedUnspent) }
        var send: suspend (ByteArray, suspend (String) -> Unit) -> CosmosTxResult = { bytes, accepted ->
            val hash = Hex.encode(CryptoPrimitives.sha256(bytes)).uppercase()
            accepted(hash)
            CosmosTxResult(hash, 21, 0)
        }
        val api: ClairveilCosmosApi = object : ClairveilCosmosApi, ClairveilPrivacyReadApi by f.runtime.api, PrivacyBlockSource {
            override suspend fun blockId(height: Long?): PrivacyBlockId? {
                blockReads++
                return block?.takeIf { it.height == height }
            }
            override suspend fun getAccountInfo(address: String): CosmosAccountInfo = CosmosAccountInfo(address, 7, 3)
            override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
                assertEquals(20, stateHeight.toInt())
                queries++
                return evidence(nullifiers)
            }
            override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = error("Acceptance-aware broadcast must be used")
            override suspend fun broadcastTx(txRaw: ByteArray, onAccepted: suspend (String) -> Unit): CosmosTxResult {
                broadcasts++
                return send(txRaw, onAccepted)
            }
        }
        val signer = object : CosmosClairveilSigner {
            override suspend fun address(prefix: String): String = address
            override suspend fun publicKey(): ByteArray = byteArrayOf(2) + ByteArray(32) { 0x11 }
            override suspend fun signDirect(signDocBytes: ByteArray): ByteArray {
                signed++
                assertTrue(signDocBytes.isNotEmpty())
                afterSign()
                return ByteArray(64) { 0x33 }
            }
        }
        val config = ClairveilCosmosConfig("https://query.example.invalid", chainId = "fixture-chain-1", accountPrefix = "clair", denom = "uclair", feeAmount = "5000uclair", gasLimit = 300_000)
        fun submitter(snapshots: AuditProofSnapshotSource = AuditProofSnapshotSource { f.snapshot() }): CosmosV2Submitter =
            CosmosV2Submitter(config, api, signer, snapshots, nowUnix = { now })
    }

    @Test fun standaloneWriterRechecksPinnedSpendsAfterApprovalButDoesNotRecheckAnInputlessDeposit(): Unit = runBlocking {
        for (kind in listOf(AuditKind.WITHDRAW, AuditKind.DEPOSIT)) {
            val h = Harness()
            if (kind == AuditKind.DEPOSIT) h.address = Bech32.encode("clair", ByteArray(20) { 0x31 })
            val proof = h.f.verified(kind)
            val runtime = h.f.snapshot().runtime
            val pin = PrivacyBlockId(h.f.runtime.chain, runtime.stateHeight, Bytes32.from(ByteArray(32) { 1 }))
            val snapshot = h.f.artifacts.snapshot(runtime.atBlock(pin))
            h.block = pin
            h.afterSign = {
                h.evidence = { selected ->
                    h.block = pin.copy(hash = Bytes32.from(ByteArray(32) { 2 }))
                    selected.map(NullifierStatus::verifiedUnspent)
                }
            }
            val writer = h.submitter(AuditProofSnapshotSource { snapshot })
            if (kind == AuditKind.DEPOSIT) {
                assertEquals(21L, writer.submit(proof).heightOrBlock)
                assertEquals(0, h.blockReads)
                assertEquals(1, h.broadcasts)
            } else {
                assertThrows(IllegalStateException::class.java) { runBlocking { writer.submit(proof) } }
                assertEquals(2, h.blockReads)
                assertEquals(0, h.broadcasts)
            }
            assertEquals(1, h.signed)
        }
    }

    @Test
    fun walletSharesExactlyOneSnapshotAndSelectedCheckAtEachSubmissionBoundary(): Unit = runBlocking {
        for (shared in listOf(true, false)) V2SpendFixture().use { spend ->
            val h = Harness()
            val (p, inputs) = spend.spend(AuditKind.WITHDRAW)
            var loads = 0
            var rootChecks = 0
            spend.onSnapshot = { loads++ }
            val manager = ClairveilNoteReservationManager("wallet", ByteArray(32) { 3 })
            val writerSnapshots = if (shared) spend.snapshots else AuditProofSnapshotSource { spend.snapshots.load() }
            val handle = ClairveilV2OperationPreparer(
                spend.session,
                h.api,
                spend.snapshots,
                manager,
                h.submitter(writerSnapshots).walletSubmitter(),
                { h.now }
            ).prepareSpend(p, inputs, relayedWithdraw = false) { rootChecks++ }
            loads = 0; h.queries = 0; rootChecks = 0
            h.afterSign = {
                assertEquals(if (shared) 1 else 2, loads)
                assertEquals(if (shared) 1 else 2, h.queries)
                assertEquals(1, rootChecks)
            }

            assertEquals(21L, handle.submit().heightOrBlock)
            assertEquals(if (shared) 2 else 4, loads)
            assertEquals(if (shared) 2 else 4, h.queries)
            assertEquals(2, rootChecks)
            assertEquals(1, h.broadcasts)
        }
    }

    @Test
    fun guardedWalletSubmissionRejectsSpentNotesOrInvalidRootDuringApprovalBeforeBroadcast(): Unit = runBlocking {
        for (spent in listOf(true, false)) V2SpendFixture().use { spend ->
            val h = Harness()
            val (p, inputs) = spend.spend(AuditKind.WITHDRAW)
            var rootValid = true
            val manager = ClairveilNoteReservationManager("wallet", ByteArray(32) { 3 })
            val handle = ClairveilV2OperationPreparer(
                spend.session,
                h.api,
                spend.snapshots,
                manager,
                h.submitter(spend.snapshots).walletSubmitter(),
                { h.now }
            ).prepareSpend(p, inputs, relayedWithdraw = false) { check(rootValid) }
            h.afterSign = {
                if (spent) h.evidence = { it.map(NullifierStatus::spent) } else rootValid = false
            }

            assertThrows(Exception::class.java) { runBlocking { handle.submit() } }
            assertEquals(1, h.signed)
            assertEquals(0, h.broadcasts)
            assertEquals(NoteReservationStatus.REPLAN_REQUIRED, manager.store.listReservations().single().status)
        }
    }

    @Test
    fun everyActionUsesV2MessagesAndRealSignedByteIdentityBeforeAcceptance(): Unit = runBlocking {
        for (kind in AuditKind.entries) {
            val h = Harness()
            if (kind == AuditKind.DEPOSIT) h.address = Bech32.encode("clair", ByteArray(20) { 0x31 })
            val events = mutableListOf<String>()
            val observer = object : PrivacySubmissionObserver {
                override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) {
                    events += "attempt"
                    assertEquals(Hex.encode(CryptoPrimitives.sha256(signedTransaction)).uppercase(), expectedTxHash)
                    signedTransaction.fill(0)
                }
                override suspend fun accepted(txHash: String) { events += "accepted" }
            }
            val result = h.submitter().submit(h.f.verified(kind), observer)
            assertEquals(listOf("attempt", "accepted"), events)
            assertEquals(21L, result.heightOrBlock)
            assertEquals(1, h.signed)
            assertEquals(1, h.broadcasts)
            assertEquals(if (kind == AuditKind.DEPOSIT) 0 else 2, h.queries)
        }
    }

    @Test
    fun expiryRotationHaltSpentInputOrWalletSwitchDuringApprovalNeverBroadcast(): Unit = runBlocking {
        for (mode in 0..4) {
            val h = Harness()
            val proof = h.f.verified(AuditKind.WITHDRAW)
            h.afterSign = {
                when (mode) {
                    0 -> h.now = proof.intent.expiresAtUnix
                    1 -> h.f.runtime.recordIndex = 1
                    2 -> h.f.runtime.scheduleOverride = org.json.JSONObject(h.f.runtime.record().getJSONObject("schedule").toString()).put("halted", true).toString()
                    3 -> h.evidence = { it.map(NullifierStatus::spent) }
                    4 -> h.address = Bech32.encode("clair", ByteArray(20) { 0x63 })
                }
            }
            assertThrows(Exception::class.java) { runBlocking { h.submitter().submit(proof) } }
            assertEquals(1, h.signed)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test
    fun incompleteDuplicateUnknownSpentOrUnavailableEvidenceNeverRequestsASignature(): Unit = runBlocking {
        for (mode in 0..5) {
            val h = Harness()
            val proof = h.f.verified(AuditKind.TRANSFER)
            h.evidence = { inputs ->
                when (mode) {
                    0 -> emptyList()
                    1 -> listOf(NullifierStatus.verifiedUnspent(inputs[0]), NullifierStatus.verifiedUnspent(inputs[0]))
                    2 -> inputs.map(NullifierStatus::unknown)
                    3 -> inputs.map(NullifierStatus::spent)
                    4 -> inputs.map(NullifierStatus::verifiedUnspent) + NullifierStatus.verifiedUnspent(Bytes32.from(ByteArray(31) + byteArrayOf(1)))
                    else -> error("node offline")
                }
            }
            assertThrows(Exception::class.java) { runBlocking { h.submitter().submit(proof) } }
            assertEquals(0, h.signed)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test
    fun missingMismatchedDuplicateAcknowledgementsAndUncommittedResultsAreNotSuccess(): Unit = runBlocking {
        for (mode in 0..4) {
            val h = Harness()
            val proof = h.f.verified(AuditKind.WITHDRAW)
            h.send = { bytes, accepted ->
                val hash = Hex.encode(CryptoPrimitives.sha256(bytes)).uppercase()
                when (mode) {
                    0 -> CosmosTxResult(hash, 21, 0)
                    1 -> { accepted("0".repeat(64)); CosmosTxResult(hash, 21, 0) }
                    2 -> { accepted(hash); accepted(hash); CosmosTxResult(hash, 21, 0) }
                    3 -> { accepted(hash); CosmosTxResult(hash, null, 0) }
                    else -> { accepted(hash); CosmosTxResult("0".repeat(64), 21, 0) }
                }
            }
            assertThrows(Exception::class.java) { runBlocking { h.submitter().submit(proof) } }
            assertEquals(1, h.broadcasts)
        }
    }

    @Test
    fun rejectedBroadcastAndCancelledApprovalAreNeverRetried(): Unit = runBlocking {
        for (cancel in listOf(false, true)) {
            val h = Harness()
            val proof = h.f.verified(AuditKind.WITHDRAW)
            if (cancel) h.afterSign = { throw CancellationException("Host declined approval") }
            h.send = { _, _ -> CosmosTxResult("", null, 7, "rejected") }
            assertThrows(Exception::class.java) { runBlocking { h.submitter().submit(proof) } }
            assertEquals(if (cancel) 0 else 1, h.broadcasts)
        }
    }
}
