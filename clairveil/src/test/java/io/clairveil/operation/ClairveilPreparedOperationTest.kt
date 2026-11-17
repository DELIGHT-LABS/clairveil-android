package io.clairveil.operation

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.transaction.TxResult
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.ClairveilNoteReservationStore
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationRecord
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.reservation.NoteReservationTransition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilPreparedOperationTest {
    @Test
    fun hostCanDiscardAllInputsWithoutSigningOrBroadcasting(): Unit = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        val operation = operation(store, inputCount = 2) { _, _ -> error("must not submit") }
        operation.discard()
        val records = store.listReservations()
        assertEquals(2, records.size)
        assertTrue(records.all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
        assertTrue(records.all { it.broadcastAttemptCount == 0 && it.metadata["proof_discarded"] == "true" })
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.handoff("payload") } }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.discard() } }
    }

    @Test
    fun discardCannotReleaseAnOperationWhoseSubmissionAlreadyStarted() = runBlocking {
        val store = InMemoryClairveilNoteReservationStore()
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val operation = operation(store) { _, observer ->
            started.complete(Unit)
            proceed.await()
            observer.beforeBroadcast(byteArrayOf(7), "transaction")
            observer.accepted("transaction")
            TxResult("transaction")
        }
        val submission = async { operation.submit() }
        started.await()
        assertTrue(runCatching { operation.discard() }.exceptionOrNull() is IllegalStateException)
        proceed.complete(Unit)
        assertEquals("transaction", submission.await().txHash)
        assertEquals(NoteReservationStatus.SUBMITTED, store.listReservations().single().status)
    }

    @Test
    fun failedDiscardPersistenceNeverReopensTheHandle(): Unit = runSuspend {
        val base = InMemoryClairveilNoteReservationStore()
        val store = object : ClairveilNoteReservationStore by base {
            override suspend fun compareAndSetReservationStatusBatch(transitions: List<NoteReservationTransition>): List<NoteReservationRecord> {
                if (transitions.any { it.to == NoteReservationStatus.REPLAN_REQUIRED }) error("store unavailable")
                return base.compareAndSetReservationStatusBatch(transitions)
            }
        }
        val operation = operation(store) { _, _ -> error("must not submit") }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.discard() } }
        assertEquals(NoteReservationStatus.PROOF_READY, base.listReservations().single().status)
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
    }

    @Test
    fun submissionIsRecordedAtNetworkBoundaryAndCannotBeRepeated() = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        var calls = 0
        val operation = operation(store) { request, observer ->
            calls++
            assertEquals("request", request)
            assertFalse(store.listReservations().single().broadcastInFlight)
            observer.beforeBroadcast(byteArrayOf(7), "transaction")
            val attempt = store.listReservations().single()
            assertTrue(attempt.broadcastInFlight)
            assertEquals("transaction", attempt.submittedTxHash)
            assertEquals(1, attempt.broadcastAttemptCount)
            observer.accepted("transaction")
            TxResult("transaction")
        }
        assertEquals(store.listReservations().single().operationId, operation.operationId)
        assertEquals("transaction", operation.submit().txHash)
        assertEquals(NoteReservationStatus.SUBMITTED, store.listReservations().single().status)
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
        assertEquals(1, calls)
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.discard() } }
        assertEquals(NoteReservationStatus.SUBMITTED, store.listReservations().single().status)
    }

    @Test
    fun lostResponsePreservesPredictedTxAndBlocksRedispatch(): Unit = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        val operation = operation(store) { _, observer ->
            observer.beforeBroadcast(byteArrayOf(9), "predicted")
            error("lost response")
        }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
        val record = store.listReservations().single()
        assertEquals(NoteReservationStatus.UNKNOWN, record.status)
        assertEquals("predicted", record.submittedTxHash)
        assertTrue(record.txBytesHash.isNotBlank())
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
    }

    @Test
    fun uncertainSubmittedWriteKeepsIdentityButNeverReportsSuccessfulReceipt() = runSuspend {
        for (commitFirst in listOf(false, true)) {
            val base = InMemoryClairveilNoteReservationStore()
            val store = object : ClairveilNoteReservationStore by base {
                override suspend fun compareAndSetReservationStatusBatch(transitions: List<NoteReservationTransition>): List<NoteReservationRecord> {
                    if (transitions.any { it.to == NoteReservationStatus.SUBMITTED }) {
                        if (commitFirst) base.compareAndSetReservationStatusBatch(transitions)
                        error("bookkeeping failed")
                    }
                    return base.compareAndSetReservationStatusBatch(transitions)
                }
            }
            val operation = operation(store) { _, observer ->
                observer.beforeBroadcast(byteArrayOf(7))
                observer.accepted("known")
                TxResult("known")
            }
            assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
            val record = base.listReservations().single()
            assertEquals(if (commitFirst) NoteReservationStatus.SUBMITTED else NoteReservationStatus.UNKNOWN, record.status)
            assertEquals("known", record.submittedTxHash)
            assertFalse(record.broadcastInFlight)
        }
    }

    @Test
    fun wrongAcknowledgementNeverReplacesTheSignedTxIdentity() = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        val operation = operation(store) { _, observer ->
            observer.beforeBroadcast(byteArrayOf(7), "signed")
            observer.accepted("other")
            TxResult("other")
        }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
        val record = store.listReservations().single()
        assertEquals(NoteReservationStatus.UNKNOWN, record.status)
        assertEquals("signed", record.submittedTxHash)
    }

    @Test
    fun rejectedSignatureAllowsReplanWithoutRecordingAnAttempt() = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        val operation = operation(store) { _, _ -> throw java.util.concurrent.CancellationException("signer rejected") }
        assertThrows(java.util.concurrent.CancellationException::class.java) { runSuspend { operation.submit() } }
        val record = store.listReservations().single()
        assertEquals(NoteReservationStatus.REPLAN_REQUIRED, record.status)
        assertEquals(0, record.broadcastAttemptCount)
    }

    @Test
    fun receiptFailurePreservesAcceptedHashAndDoesNotReportSuccess() = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        val operation = operation(store) { _, observer ->
            observer.beforeBroadcast(byteArrayOf(7))
            observer.accepted("accepted")
            error("receipt timeout")
        }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
        val record = store.listReservations().single()
        assertEquals(NoteReservationStatus.SUBMITTED, record.status)
        assertEquals("accepted", record.submittedTxHash)
        assertTrue(record.txBytesHash.isNotBlank())
    }

    @Test
    fun relayHandoffConsumesLocalSubmission(): Unit = runSuspend {
        val store = InMemoryClairveilNoteReservationStore()
        val operation = operation(store) { _, _ -> error("must not submit") }
        assertEquals("request", operation.handoff("payload"))
        assertEquals("true", store.listReservations().single().metadata["relay_handed_off"])
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.submit() } }
        assertThrows(IllegalStateException::class.java) { runSuspend { operation.discard() } }
        assertEquals(NoteReservationStatus.PROOF_READY, store.listReservations().single().status)
    }

    private suspend fun operation(
        store: ClairveilNoteReservationStore,
        inputCount: Int = 1,
        submitter: suspend (String, PrivacySubmissionObserver) -> TxResult
    ): ClairveilPreparedOperation<String> {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 3 }))
        val inputs = List(inputCount) { index ->
            val note = core.createNote(AssetId("utest"), BaseUnits.of(7L + index), material.shieldedAddress)
            val commitment = core.noteCommitment(note)
            SpendableNote(note, commitment, MerklePath(commitment, listOf(commitment), 0), core.nullifier(note))
        }
        val manager = ClairveilNoteReservationManager("owner", ByteArray(32) { 5 }, store)
        val batch = manager.prepareSpendableReservation(inputs, ClairveilNoteReservationManager.KIND_TRANSFER)
        val ready = manager.markProofReady(batch, "payload")
        return ClairveilPreparedOperation("request", manager, ready, submitter)
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return requireNotNull(result).getOrThrow()
    }
}
