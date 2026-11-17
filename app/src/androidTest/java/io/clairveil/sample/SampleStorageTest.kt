package io.clairveil.sample

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanValidationStateSnapshotV2
import io.clairveil.core.types.Bytes32
import io.clairveil.reservation.InitialNoteReservationRecord
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.reservation.NoteReservationTransition
import io.clairveil.sample.data.KeystoreCipher
import io.clairveil.sample.data.SampleDatabase
import io.clairveil.sample.data.SqliteNoteStore
import io.clairveil.sample.data.SqliteReservationStore
import io.clairveil.storage.ClairveilNoteStoreScanCommit
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SampleStorageTest {
    @Test fun keystoreCipherRejectsTamperingAndDifferentNamespaces() {
        val cipher = KeystoreCipher("sample.instrumentation.${UUID.randomUUID()}")
        val data = cipher.encrypt("notes:A", "secret".encodeToByteArray())
        assertTrue(cipher.decrypt("notes:A", cipher.encrypt("notes:A", byteArrayOf())).isEmpty())
        assertEquals("secret", cipher.decrypt("notes:A", data).toString(Charsets.UTF_8))
        assertThrows(Exception::class.java) { cipher.decrypt("notes:B", data) }
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { cipher.decrypt("notes:A", data) }
    }

    @Test fun sqliteNoteCheckpointIsAtomicAndReloadRequiresFreshUnspentEvidence(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${UUID.randomUUID()}.db"
        val core = ClairveilCore()
        val material = RootSeed.fromBytes(ByteArray(32) { 3 }).use { core.derivePrivacyMaterial(it) }
        val scope = PrivacyNoteScope.auditV2("test-chain", "privacy", material.shieldedAddress.encoded, Bytes32.from(ByteArray(32) { 1 }))
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(8), material.shieldedAddress)
        val stored = StoredNote(scope.chainId, core.noteCommitment(note), note, nullifier = core.nullifier(note))
        val cursor = PrivacyScanCursorV1(scope.chainId, 10, 1, 0)
        try {
            SampleDatabase(context, name).use { db ->
                val store = SqliteNoteStore(db, "notes", scope)
                store.bindScope(scope)
                store.commitScan(ClairveilNoteStoreScanCommit(scope.chainId, listOf(stored), nullifierStatuses = listOf(NullifierStatus.verifiedUnspent(stored.nullifier!!)), privacyScanCursor = cursor, privacyScanValidationState = PrivacyScanValidationStateSnapshotV2(), scope = scope))
                assertEquals(NoteSpendState.VERIFIED_UNSPENT, store.listTracked().single().state)
                assertThrows(Exception::class.java) { runBlocking { store.commitScan(ClairveilNoteStoreScanCommit(scope.chainId, privacyScanCursor = cursor.copy(height = 11), privacyScanValidationState = PrivacyScanValidationStateSnapshotV2(), expectedPrivacyCursor = null, scope = scope)) } }
                assertEquals(cursor, store.readPrivacyScanCheckpoint(scope.chainId).cursor)
            }
            SampleDatabase(context, name).use { db ->
                val restored = SqliteNoteStore(db, "notes", scope)
                assertEquals(NoteSpendState.UNVERIFIED, restored.listTracked().single().state)
                assertEquals(cursor, restored.readPrivacyScanCheckpoint(scope.chainId).cursor)
                restored.setNullifierStatuses(listOf(NullifierStatus.spent(stored.nullifier!!)))
            }
            SampleDatabase(context, name).use { db ->
                val restored = SqliteNoteStore(db, "notes", scope)
                assertEquals(NoteSpendState.SPENT, restored.listTracked().single().state)
                restored.resetScan()
                assertTrue(restored.listTracked().isEmpty())
                assertEquals(null, restored.readPrivacyScanCheckpoint(scope.chainId).cursor)
            }
        } finally { material.close(); context.deleteDatabase(name) }
    }

    @Test fun encryptedPartitionLargerThanACursorWindowSurvivesSuspensionAndFailedUpdate(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${UUID.randomUUID()}.db"
        val original = "0123456789abcdef".repeat(150_000)
        try {
            SampleDatabase(context, name).use { db ->
                db.update("large") { kotlinx.coroutines.delay(5); it.put("record", original) }
                assertThrows(IllegalStateException::class.java) { runBlocking { db.update<Unit>("large") { it.remove("record"); kotlinx.coroutines.delay(5); error("rollback") } } }
                assertEquals(original, db.read("large") { it.getString("record") })
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun reservationBatchWritesRollbackTogetherAndSurviveDatabaseReopen(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${UUID.randomUUID()}.db"
        try {
            SampleDatabase(context, name).use { db ->
                val store = SqliteReservationStore(db, "reservations")
                store.createReservationBatch(listOf("a", "b").map { InitialNoteReservationRecord(it, "operation", "owner", it, "index", "transfer", it, "1", "", 1, 0) })
                assertThrows(Exception::class.java) { runBlocking { store.compareAndSetReservationStatusBatch(listOf(NoteReservationTransition("a", NoteReservationStatus.RESERVED, NoteReservationStatus.RELEASED), NoteReservationTransition("b", NoteReservationStatus.PROVING, NoteReservationStatus.RELEASED))) } }
                assertTrue(store.listReservations().all { it.status == NoteReservationStatus.RESERVED })
            }
            SampleDatabase(context, name).use { db -> assertEquals(2, SqliteReservationStore(db, "reservations").listReservations().size) }
        } finally { context.deleteDatabase(name) }
    }
}
