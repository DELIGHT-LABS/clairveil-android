package io.clairveil.operation.v2

import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.query.PrivacyBlockSource
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.AuditProofSnapshotSource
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
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ClairveilV2OperationPreparerTest {
    private class Harness : AutoCloseable {
        val f = V2SpendFixture()
        var evidence: suspend (List<Bytes32>) -> List<NullifierStatus> = { it.map(NullifierStatus::verifiedUnspent) }
        var sends = 0
        val manager = ClairveilNoteReservationManager(
            "scoped-owner",
            ByteArray(32) { 3 },
            store = InMemoryClairveilNoteReservationStore(clockMillis = { 100000 }),
            clockMillis = { 100000 }
        )
        val queries: ClairveilV2ReadQueries = object : ClairveilV2ReadQueries by f.f.runtime.api, PrivacyBlockSource by f.f.runtime.api {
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
        fun preparer(snapshots: AuditProofSnapshotSource = f.snapshots): ClairveilV2OperationPreparer =
            ClairveilV2OperationPreparer(f.session, queries, snapshots, manager, submitter, { f.now })
        fun pinRuntime(marker: Int = 1) {
            val runtime = f.f.runtime
            val hash = Base64.getEncoder().encodeToString(ByteArray(32) { marker.toByte() })
            runtime.blockResponse = { """{"block_id":{"hash":"$hash"},"sdk_block":{"header":{"chain_id":"${runtime.chain}","height":"20"}}}""" }
        }
        override fun close() { f.close() }
    }

    @Test fun defaultLowLevelSpendCheckRejectsAForkDuringItsLastNullifierRead(): Unit = runBlocking {
        Harness().use { h ->
            h.pinRuntime()
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            var checks = 0
            h.evidence = {
                if (++checks == 3) h.pinRuntime(2)
                it.map(NullifierStatus::verifiedUnspent)
            }

            assertThrows(IllegalStateException::class.java) { runBlocking { h.preparer().prepareSpend(p, inputs) } }

            assertEquals(3, checks)
            assertEquals(1, h.f.proverCalls)
            assertEquals(NoteReservationStatus.RELEASED, h.manager.store.listReservations().single().status)
        }
    }

    @Test
    fun checksUseFiveBoundarySnapshotsInsteadOfSevenPreparationLoads(): Unit = runBlocking {
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            val events = mutableListOf<String>()
            h.f.onSnapshot = { events += "runtime" }
            h.f.onWitness = {
                assertEquals(NoteReservationStatus.PROVING, h.manager.store.listReservations().single().status)
                events += "witness"
            }
            h.evidence = {
                assertEquals(p.intent.nullifiers, it)
                events += "selected"
                it.map(NullifierStatus::verifiedUnspent)
            }
            h.f.onProof = { events += "prover" }
            h.f.verify = { events += "verify"; true }

            h.preparer().prepareSpend(p, inputs, relayedWithdraw = false) { events += "root" }.discard()
            assertEquals(
                listOf(
                    "runtime", "selected", "root", // Reservation preflight no longer loads its own runtime.
                    "runtime", "witness",
                    "runtime", "selected", "root", "prover",
                    "runtime", "verify",
                    "runtime", "selected", "root" // Final spend validation shares the post-verification load.
                ),
                events
            )
        }
    }

    @Test
    fun pinnedRootAndSelectedReadsOverlapButCanonicalCheckAndReservationWaitForBoth(): Unit = runBlocking {
        withTimeout(10_000) {
            Harness().use { h ->
                h.pinRuntime()
                val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
                val selectedEntered = CompletableDeferred<Unit>()
                val rootEntered = CompletableDeferred<Unit>()
                val releaseSelected = CompletableDeferred<Unit>()
                val releaseRoot = CompletableDeferred<Unit>()
                val rootReturned = CompletableDeferred<Unit>()
                var canonicalChecks = 0
                h.evidence = {
                    if (selectedEntered.complete(Unit)) releaseSelected.await()
                    it.map(NullifierStatus::verifiedUnspent)
                }
                val preparing = async {
                    h.preparer().prepareSpend(p, inputs, relayedWithdraw = false, verifyCanonical = {
                        assertTrue(rootReturned.isCompleted && releaseSelected.isCompleted)
                        canonicalChecks++
                    }) { snapshot ->
                        assertEquals(20L, snapshot.runtime.block?.height)
                        if (rootEntered.complete(Unit)) {
                            releaseRoot.await()
                            rootReturned.complete(Unit)
                        }
                    }
                }
                selectedEntered.await()
                rootEntered.await()
                releaseRoot.complete(Unit)
                rootReturned.await()
                assertTrue(h.manager.store.listReservations().isEmpty())
                assertEquals(0, h.f.proverCalls)
                releaseSelected.complete(Unit)
                preparing.await().discard()
                assertEquals(3, canonicalChecks)
                assertEquals(1, h.f.proverCalls)
            }
        }
    }

    @Test
    fun onlyExactSpentEvidenceAtAnOptedInPinnedPreflightCanRequestCompanionReselection(): Unit = runBlocking {
        for (mode in listOf("spent", "unknown", "duplicate", "fork", "expired", "after-verifier")) Harness().use { h ->
            h.pinRuntime()
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            val selected = p.intent.nullifiers
            val secondary = NullifierStatus.spent(selected.last())
            if (mode == "after-verifier") {
                h.f.verify = { h.evidence = { listOf(NullifierStatus.verifiedUnspent(selected.first()), secondary) }; true }
            } else {
                h.evidence = {
                    when (mode) {
                        "unknown" -> listOf(NullifierStatus.unknown(selected.first()), secondary)
                        "duplicate" -> listOf(secondary, secondary)
                        else -> listOf(NullifierStatus.verifiedUnspent(selected.first()), secondary)
                    }
                }
            }
            val failure = assertThrows(Exception::class.java) {
                runBlocking {
                    h.preparer().prepareSpend(
                        p,
                        inputs,
                        relayedWithdraw = false,
                        allowCompanionReselection = true,
                        verifyCanonical = {
                            check(mode != "fork") { "Anchor replaced" }
                            if (mode == "expired") h.f.now = p.intent.expiresAtUnix
                        }
                    ) { }
                }
            }
            if (mode == "spent") {
                assertTrue(failure is SelectedInputsAlreadySpent)
                assertEquals(setOf(selected.last()), (failure as SelectedInputsAlreadySpent).nullifiers)
            } else {
                assertFalse(failure is SelectedInputsAlreadySpent)
                assertEquals(
                    when (mode) {
                        "unknown" -> "Selected V2 input usage is unknown"
                        "duplicate" -> "Nullifier response must cover exactly the selected V2 inputs"
                        "fork" -> "Anchor replaced"
                        "expired" -> "Stale V2 spend preparation"
                        else -> "Every selected V2 input must be verified unspent"
                    },
                    failure.message
                )
            }
            assertEquals(if (mode == "after-verifier") 1 else 0, h.f.proverCalls)
            val reservations = h.manager.store.listReservations()
            if (mode == "after-verifier") {
                assertEquals(List(inputs.size) { NoteReservationStatus.RELEASED }, reservations.map { it.status })
            } else {
                assertTrue(reservations.isEmpty())
            }
        }
    }

    @Test
    fun distinctSpendSourceIsStillCheckedBeforeDisclosure(): Unit = runBlocking {
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            var loads = 0
            val separate = AuditProofSnapshotSource {
                val snapshot = h.f.f.snapshot()
                if (++loads == 1) snapshot else AuditProofSnapshot(snapshot.runtime, Bytes32.from(ByteArray(32) { 8 }))
            }
            assertThrows(Exception::class.java) { runBlocking { h.preparer(separate).prepareSpend(p, inputs) } }
            assertEquals(2, loads)
            assertEquals(0, h.f.proverCalls)
            assertEquals(NoteReservationStatus.RELEASED, h.manager.store.listReservations().single().status)
        }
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
        for (mode in 0..4) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.BATCH_TRANSFER)
            h.f.onProof = {
                when (mode) {
                    0 -> error("prover offline")
                    1 -> h.f.verify = { false }
                    2 -> throw CancellationException("cancelled")
                    3 -> h.evidence = { it.map(NullifierStatus::spent) }
                    4 -> h.f.verify = { h.evidence = { it.map(NullifierStatus::spent) }; true }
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
    fun spentNoteOrChangedRootDuringWitnessNeverReachesTheProver(): Unit = runBlocking {
        for (fork in listOf(false, true)) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.TRANSFER)
            var witnessBuilt = false
            h.f.onWitness = {
                witnessBuilt = true
                if (!fork) h.evidence = { it.map(NullifierStatus::spent) }
            }
            assertThrows(Exception::class.java) {
                runBlocking {
                    h.preparer().prepareSpend(p, inputs, relayedWithdraw = false) {
                        check(!fork || !witnessBuilt) { "Block was replaced while the witness was built" }
                    }
                }
            }
            assertTrue(witnessBuilt)
            assertEquals(0, h.f.proverCalls)
            assertEquals(List(inputs.size) { NoteReservationStatus.RELEASED }, h.manager.store.listReservations().map { it.status })
            assertThrows(Exception::class.java) { p.exportWitnessScalar() }
        }
    }

    @Test
    fun expiryDuringDisclosureGuardNeverReachesTheProver(): Unit = runBlocking {
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            h.f.onWitness = {
                h.evidence = {
                    h.f.now = p.intent.expiresAtUnix
                    it.map(NullifierStatus::verifiedUnspent)
                }
            }
            assertThrows(Exception::class.java) { runBlocking { h.preparer().prepareSpend(p, inputs) } }
            assertEquals(0, h.f.proverCalls)
            assertEquals(NoteReservationStatus.RELEASED, h.manager.store.listReservations().single().status)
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
        for (expire in listOf(false, true)) Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            val handle = h.preparer().prepareSpend(p, inputs, relayedWithdraw = true)
            if (expire) h.f.now = p.intent.expiresAtUnix else h.evidence = { it.map(NullifierStatus::spent) }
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

    @Test
    fun lowLevelSpendRechecksSelectedNotesAfterApprovalBeforeJournalOrBroadcast(): Unit = runBlocking {
        Harness().use { h ->
            val (p, inputs) = h.f.spend(AuditKind.WITHDRAW)
            h.submitter = ClairveilV2Submitter { _, observer ->
                // Another device spent this note while the host was approving the signature.
                h.evidence = { it.map(NullifierStatus::spent) }
                observer.beforeBroadcast(byteArrayOf(1), "expected-tx")
                h.sends++
                error("Must not broadcast")
            }
            val handle = h.preparer().prepareSpend(p, inputs)
            assertThrows(Exception::class.java) { runBlocking { handle.submit() } }
            assertEquals(0, h.sends)
            assertEquals(NoteReservationStatus.REPLAN_REQUIRED, h.manager.store.listReservations().single().status)
        }
    }
}
