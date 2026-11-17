package io.clairveil.operation.v2

import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.reservation.AuditReservationBinding
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.StoredNote
import io.clairveil.support.V2SpendFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClairveilV2OperationPreparerTest {
    private class Harness : AutoCloseable {
        val f = V2SpendFixture()
        var evidence: (List<Bytes32>) -> List<NullifierStatus> = { it.map(NullifierStatus::verifiedUnspent) }
        var sends = 0
        val manager = ClairveilNoteReservationManager(
            "scoped-owner",
            ByteArray(32) { 3 },
            store = InMemoryClairveilNoteReservationStore(clockMillis = { 100000 }),
            clockMillis = { 100000 }
        )
        val queries: ClairveilV2ReadQueries = object : ClairveilV2ReadQueries by f.f.runtime.api {
            override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
                assertEquals(20L, stateHeight)
                return evidence(nullifiers)
            }
        }
        var submitter = ClairveilV2Submitter { _, observer ->
            sends++
            val bytes = byteArrayOf(1, 2, 3)
            val hash = Hex.encode(CryptoPrimitives.sha256(bytes))
            observer.beforeBroadcast(bytes, hash)
            observer.accepted(hash)
            TxResult(hash, 21)
        }
        fun preparer(): ClairveilV2OperationPreparer = ClairveilV2OperationPreparer(f.session, queries, f.snapshots, manager, submitter, { f.now })
        override fun close() { f.close() }
    }

    @Test
    fun transferWithdrawAndBatchReserveAllInputsAndRemainSubmittedUntilScanEvidence(): Unit = runBlocking {
        for (kind in listOf(AuditKind.TRANSFER, AuditKind.WITHDRAW, AuditKind.BATCH_TRANSFER)) Harness().use { h ->
            val (p, inputs) = h.f.spend(kind)
            val handle = h.preparer().prepareSpend(p, inputs)
            val ready = h.manager.store.listReservations()
            assertEquals(inputs.size, ready.size)
            assertTrue(ready.all { it.status == NoteReservationStatus.PROOF_READY })
            assertTrue(ready.all { AuditReservationBinding.fromMetadata(it.metadata).validFor(h.f.f.snapshot(), 100) })
            assertTrue(ready.all { it.payloadHash == handle.payloadHash && it.metadata.keys.none { k -> "witness" in k || "scalar" in k } })
            handle.submit()
            assertEquals(1, h.sends)
            assertTrue(h.manager.store.listReservations().all { it.status == NoteReservationStatus.SUBMITTED })
            assertThrows(Exception::class.java) { runBlocking { handle.submit() } }
            h.manager.reconcileSpentNotes(inputs.map { StoredNote("fixture-chain-1", it.commitment, it.note, NoteSpendState.SPENT, nullifier = it.nullifier, format = ClairveilNoteFormat.AUDIT_V2) })
            assertTrue(h.manager.store.listReservations().all { it.status == NoteReservationStatus.CONFIRMED_SPENT })
        }
    }

    @Test
    fun unverifiedOrIncompleteEvidenceCannotReserveOrReachTheProver(): Unit = runBlocking {
        for (mode in 0..5) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            h.evidence = { ns ->
                when (mode) {
                    0 -> emptyList()
                    1 -> listOf(NullifierStatus.verifiedUnspent(ns[0]), NullifierStatus.verifiedUnspent(ns[0]))
                    2 -> ns.map(NullifierStatus::unknown)
                    3 -> ns.map(NullifierStatus::spent)
                    4 -> ns.map(NullifierStatus::verifiedUnspent) + NullifierStatus.spent(Bytes32.from(ByteArray(31) + byteArrayOf(1)))
                    else -> error("query unavailable")
                }
            }
            assertThrows(Exception::class.java) { runBlocking { h.preparer().prepareSpend(p, inputs) } }
            assertEquals(0, h.f.proverCalls)
            assertTrue(h.manager.store.listReservations().isEmpty())
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun proofFailureRejectionCancellationAndNewSpentEvidenceReleaseTheEntireInputBatch(): Unit = runBlocking {
        for (mode in 0..3) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.BATCH_TRANSFER)
            h.f.onProof = {
                when (mode) {
                    0 -> error("prover offline")
                    1 -> h.f.verify = { false }
                    2 -> throw CancellationException("cancelled")
                    3 -> h.evidence = { it.map(NullifierStatus::spent) }
                }
            }
            assertThrows(Exception::class.java) { runBlocking { h.preparer().prepareSpend(p, inputs) } }
            val records = h.manager.store.listReservations()
            assertEquals(inputs.size, records.size)
            assertEquals(1, h.f.proverCalls)
            assertTrue(records.all { it.status == NoteReservationStatus.RELEASED })
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun mismatchedInputsAndRelayRequestsForPreliminaryTransfersFailBeforeReservation(): Unit = runBlocking {
        for (mode in 0..3) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            val selected = when (mode) {
                0 -> inputs.reversed()
                1 -> listOf(inputs[0].copy(commitment = Bytes32.from(ByteArray(31) + byteArrayOf(1))), inputs[1])
                2 -> listOf(inputs[0].copy(merklePath = inputs[0].merklePath.copy(root = Bytes32.from(ByteArray(31) + byteArrayOf(1)))), inputs[1])
                else -> inputs
            }
            assertThrows(Exception::class.java) { runBlocking { h.preparer().prepareSpend(p, selected, relayedWithdraw = mode == 3) } }
            assertEquals(0, h.f.proverCalls)
            assertTrue(h.manager.store.listReservations().isEmpty())
        }
    }

    @Test
    fun concurrentReuseCannotClearTheFirstAttemptsSecretsOrReserveTheSameInputsTwice(): Unit = runBlocking {
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            h.f.onProof = { entered.complete(Unit); resume.await() }
            val preparer = h.preparer()
            val first = async { preparer.prepareSpend(p, inputs) }
            entered.await()
            assertThrows(Exception::class.java) { runBlocking { preparer.prepareSpend(p, inputs) } }
            p.requireOpen()
            val rival = AuditPlaintext(p.intent.kind, List(p.intent.kind.plaintextFields) { Bytes32.from(ByteArray(32)) }).use {
                AuditProofPreparation.prepare(h.f.f.snapshot(), p.intent, it, AuditFieldCipher.developmentJvm())
            }
            assertThrows(Exception::class.java) { runBlocking { preparer.prepareSpend(rival, inputs) } }
            assertThrows(Exception::class.java) { rival.requireOpen() }
            resume.complete(Unit)
            first.await().discard()
            assertEquals(inputs.size, h.manager.store.listReservations().size)
            assertEquals(1, h.f.proverCalls)
        }
    }

    @Test
    fun onlyFinalWithdrawCanBeHandedOffAndExportIsCheckedForFreshness(): Unit = runBlocking {
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            val handle = h.preparer().prepareSpend(p, inputs, relayedWithdraw = true)
            val exported = handle.handoff(handle.payloadHash)
            assertEquals(AuditKind.WITHDRAW, exported.intent.kind)
            assertTrue(h.manager.store.listReservations().all { it.metadata["relay_handed_off"] == "true" })
            assertEquals(0, h.sends)
            assertThrows(Exception::class.java) { runBlocking { handle.submit() } }
        }
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            val handle = h.preparer().prepareSpend(p, inputs)
            assertThrows(Exception::class.java) { runBlocking { handle.handoff(handle.payloadHash) } }
            handle.discard()
            assertTrue(h.manager.store.listReservations().all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
        }
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            val handle = h.preparer().prepareSpend(p, inputs, relayedWithdraw = true)
            h.f.now = p.intent.expiresAtUnix
            assertThrows(Exception::class.java) { runBlocking { handle.handoff(handle.payloadHash) } }
            assertTrue(h.manager.store.listReservations().all { it.metadata["relay_handed_off"] != "true" })
            assertEquals(NoteReservationStatus.REPLAN_REQUIRED, h.manager.store.listReservations().single().status)
        }
    }

    @Test
    fun failedApprovalReplansButAmbiguousBroadcastKeepsAllInputsBlocked(): Unit = runBlocking {
        for (attempted in listOf(false, true)) Harness().use { h ->
            h.submitter = ClairveilV2Submitter { _, observer ->
                if (attempted) observer.beforeBroadcast(byteArrayOf(1), "expected-tx")
                error("lost response")
            }
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            val handle = h.preparer().prepareSpend(p, inputs)
            assertThrows(Exception::class.java) { runBlocking { handle.submit() } }
            val records = h.manager.store.listReservations()
            assertTrue(records.all { it.status == if (attempted) NoteReservationStatus.UNKNOWN else NoteReservationStatus.REPLAN_REQUIRED })
            if (attempted) assertTrue(h.manager.filterAvailableSpendableNotes(inputs).isEmpty())
        }
    }

    @Test
    fun spentOrExpiredAfterPreparationCannotReachTheChainSubmitter(): Unit = runBlocking {
        for (expire in listOf(false, true)) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            val handle = h.preparer().prepareSpend(p, inputs)
            if (expire) h.f.now = p.intent.expiresAtUnix else h.evidence = { it.map(NullifierStatus::spent) }
            assertThrows(Exception::class.java) { runBlocking { handle.submit() } }
            assertEquals(0, h.sends)
            assertFalse(h.manager.store.listReservations().any { it.status == NoteReservationStatus.SUBMITTED })
        }
    }
}
