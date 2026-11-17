package io.clairveil.reservation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReservationRestoreTest {
    private fun record(id: String = "r", lookup: String = "lookup") = NoteReservationRecord(id, "operation", "owner", lookup, "index", NoteReservationStatus.PROOF_READY, "withdraw", "note", "1", "", 1, 0, leaseOwner = "worker", leaseToken = "token", leaseUntilMillis = 100, metadata = mapOf("relay_handed_off" to "true"))

    @Test fun restoringRetainsLeaseAndRelayStateWithoutMakingNotesAvailable(): Unit = runBlocking {
        val record = record()
        val store = InMemoryClairveilNoteReservationStore.restore(listOf(record), clockMillis = { 200 })
        assertEquals(record, store.getReservation("r"))
        assertEquals(record, store.findActiveReservationByLookupKey("owner", "lookup"))
        assertThrows(Exception::class.java) { runBlocking { store.releaseReservationBatch(listOf("r"), "owner") } }
    }

    @Test fun duplicateIdentityConflictingClaimsAndBrokenLeaseAreRejected() {
        assertThrows(Exception::class.java) { InMemoryClairveilNoteReservationStore.restore(listOf(record(), record())) }
        assertThrows(Exception::class.java) { InMemoryClairveilNoteReservationStore.restore(listOf(record(), record("other"))) }
        assertThrows(Exception::class.java) { InMemoryClairveilNoteReservationStore.restore(listOf(record().copy(leaseToken = ""))) }
        assertThrows(Exception::class.java) { InMemoryClairveilNoteReservationStore.restore(listOf(record().copy(broadcastInFlight = true, broadcastAttemptCount = 0))) }
    }

    @Test fun partialSpendsQuarantineOnlyTheTouchedOperationUntilEveryInputIsProven(): Unit = runBlocking {
        val a = record("a", "na")
        val b = record("b", "nb")
        val other = record("c", "nc").copy(operationId = "other", operationSuccessEvidenceRequired = true)
        val store = InMemoryClairveilNoteReservationStore.restore(listOf(a, b, other)) { 10 }
        val one = listOf(SpentReservationEvidence("na"))
        assertEquals(listOf(NoteReservationStatus.MANUAL_REVIEW, NoteReservationStatus.MANUAL_REVIEW), store.reconcileSpentByLookupKeys("owner", one).map { it.status })
        assertEquals(other, store.getReservation("c"))
        val all = store.reconcileSpentByLookupKeys("owner", one + SpentReservationEvidence("nb"))
        assertEquals(2, all.size)
        assertTrue(all.all { it.status == NoteReservationStatus.CONFIRMED_SPENT })
        assertEquals(other, store.getReservation("c"))
    }

    @Test fun inputsCannotBeAppendedTransitionedSeparatelyOrUpdatedByAStaleWorker(): Unit = runBlocking {
        val a = record("a", "na")
        val b = record("b", "nb")
        val store = InMemoryClairveilNoteReservationStore.restore(listOf(a, b)) { 10 }
        val patch = NoteReservationPatch(leaseOwner = "worker", leaseToken = "token")
        fun update(id: String, p: NoteReservationPatch = patch) = NoteReservationTransition(id, a.status, a.status, p)
        for (transitions in listOf(listOf(update("a")), listOf(update("a"), update("a")), listOf(update("a"), update("b", patch.copy(leaseOwner = "other"))), listOf(update("a"), update("b", patch.copy(metadata = mapOf("relay_handed_off" to "false")))))) {
            assertThrows(Exception::class.java) { runBlocking { store.compareAndSetReservationStatusBatch(transitions) } }
        }
        val append = InitialNoteReservationRecord("c", a.operationId, a.ownerKeyId, "nc", "index", "withdraw", "note", "1", "", 1, 0)
        assertThrows(Exception::class.java) { runBlocking { store.createReservationBatch(listOf(append)) } }
        val fresh = append.copy(operationId = "unrelated")
        assertThrows(Exception::class.java) { runBlocking { store.createReservationBatch(listOf(fresh, fresh.copy(nullifierLookupKey = "nd"))) } }
        assertEquals(listOf(a, b), store.listReservations())
    }

    @Test fun amountBindingUsesTheSameCanonicalHashAcrossTheEntireUint128Range() {
        val manager = ClairveilNoteReservationManager("owner", ByteArray(32) { 9 })
        val max = io.clairveil.core.amount.Amount128.MAX_VALUE
        for (amount in listOf(java.math.BigInteger.ONE.shiftLeft(64), max)) {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest("uclair:$amount".encodeToByteArray())
            assertEquals(io.clairveil.core.encoding.Hex.encode(digest), manager.hashAmount("uclair", amount))
        }
        assertThrows(Exception::class.java) { manager.hashAmount("uclair", max + java.math.BigInteger.ONE) }
    }
}
