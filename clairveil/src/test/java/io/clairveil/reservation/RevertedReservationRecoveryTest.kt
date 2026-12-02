package io.clairveil.reservation

import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.transaction.MinedRevertEvidence
import io.clairveil.operation.releaseRevertedInputs
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.support.V2RuntimeFixture
import io.clairveil.wallet.ClairveilWalletReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RevertedReservationRecoveryTest {
    private val hash = "0x" + "ab".repeat(32)
    private val outcome = MinedRevertEvidence("chain", hash, 42)
    private fun input(n: Int, status: NoteReservationStatus) = NoteReservationRecord(
        reservationId = "r$n", operationId = "op", ownerKeyId = "alice", nullifierLookupKey = "key$n",
        nullifierLookupKeyId = "index", status = status, kind = "transfer", noteId = "nullifier:$n",
        amount = "3", txHash = "", height = 10, sequence = n.toLong(), submittedTxHash = hash
    )
    private val rows = listOf(input(1, NoteReservationStatus.SUBMITTED), input(2, NoteReservationStatus.UNKNOWN))
    private val unspent = rows.mapTo(mutableSetOf()) { it.noteId }

    @Test fun wholeOperationOnlyAfterFreshUnspentEvidenceAndAnAuthenticatedRevert(): Unit = runBlocking {
        val store = InMemoryClairveilNoteReservationStore.restore(rows)
        assertFalse(releaseRevertedOperation(store, "op", outcome, 41, unspent))
        assertFalse(releaseRevertedOperation(store, "op", outcome, 43, setOf(rows.first().noteId)))
        assertFalse(releaseRevertedOperation(store, "op", MinedRevertEvidence("chain", "other", 42), 43, unspent))
        assertFalse(releaseRevertedOperation(store, "other", outcome, 43, unspent))
        assertEquals(rows, store.listReservations())
        assertTrue(releaseRevertedOperation(store, "op", outcome, 42, unspent))
        assertTrue(store.listReservations().all { it.status == NoteReservationStatus.FAILED && it.metadata["checked_height"] == "42" && it.metadata["tx_hash_checked"] == hash })
        assertNull(store.findActiveReservationByLookupKey("alice", "key1"))
        assertFalse(releaseRevertedOperation(store, "op", outcome, 43, unspent))
    }

    @Test fun readerSnapshotRefusesWrongChainFutureReceiptAndOneUnverifiedOrSpentInput(): Unit = runBlocking {
        val fixture = V2RuntimeFixture()
        fixture.material.use { material ->
            val reader = ClairveilWalletReader.open(fixture.api, fixture.trust, material, InMemoryClairveilNoteStore(), V2NoteCipher())
            val asset = AssetId("uclair")
            val snapshot = reader.refreshBalance(asset)
            val nullifiers = snapshot.notes.take(2).map { requireNotNull(it.nullifier) }
            val records = rows.mapIndexed { i, record -> record.copy(noteId = "nullifier:" + nullifiers[i].toHex()) }
            val store = InMemoryClairveilNoteReservationStore.restore(records)
            val evidence = MinedRevertEvidence(fixture.chain, hash, snapshot.stateHeight)
            assertFalse(snapshot.releaseRevertedInputs(store, "op", MinedRevertEvidence("other", hash, snapshot.stateHeight)))
            assertFalse(snapshot.releaseRevertedInputs(store, "op", MinedRevertEvidence(fixture.chain, hash, snapshot.stateHeight + 1)))
            fixture.scanOverride = fixture.emptyPage(snapshot.cursor)
            fixture.failNullifiers = IllegalStateException("no fresh evidence")
            assertFalse(reader.refreshBalance(asset).releaseRevertedInputs(store, "op", evidence))
            fixture.failNullifiers = null
            val unspentSnapshot = reader.refreshBalance(asset)
            assertTrue(unspentSnapshot.releaseRevertedInputs(InMemoryClairveilNoteReservationStore.restore(records), "op", evidence))
            fixture.spent = setOf(nullifiers.last().toHex())
            assertFalse(reader.refreshBalance(asset).releaseRevertedInputs(store, "op", evidence))
            assertEquals(records, store.listReservations())
        }
    }

    @Test fun mixedOwnersAndExportedProofsCannotBeReleased(): Unit = runBlocking {
        for (second in listOf(rows.last().copy(ownerKeyId = "other"), rows.last().copy(metadata = mapOf("relay_handed_off" to "true")))) {
            val changed = listOf(rows.first(), second)
            val store = InMemoryClairveilNoteReservationStore.restore(changed)
            assertFalse(releaseRevertedOperation(store, "op", outcome, 43, unspent))
            assertEquals(changed, store.listReservations())
        }
    }

    @Test fun casRechecksTheTransactionHashInsideTheAtomicWrite(): Unit = runBlocking {
        val current = listOf(rows.first(), rows.last().copy(submittedTxHash = "different"))
        val engine = InMemoryClairveilNoteReservationStore.restore(current)
        val stale = object : ClairveilNoteReservationStore by engine {
            override suspend fun listReservations(filter: NoteReservationFilter): List<NoteReservationRecord> = rows
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { releaseRevertedOperation(stale, "op", outcome, 42, unspent) } }
        assertEquals(current, engine.listReservations())
    }
}
