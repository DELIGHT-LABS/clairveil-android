package io.clairveil.storage

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanValidationStateV2
import io.clairveil.core.types.Bytes32
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class V2StoreAtomicityTest {
    @Test
    fun aggregateBalanceMayExceedUint128ButUnknownEvidenceCannotAuthorizeSpending(): Unit = runBlocking {
        val core = ClairveilCore()
        RootSeed.fromBytes(ByteArray(32) { 2 }).use { seed ->
            core.derivePrivacyMaterial(seed).use { owner ->
                val scope = PrivacyNoteScope.auditV2("test-chain", "privacy", owner.shieldedAddress.encoded, Bytes32.from(ByteArray(32) { 1 }))
                val store = InMemoryClairveilNoteStore(); store.bindScope(scope)
                val notes = List(2) { core.createNote(AssetId("utest"), BaseUnits(Amount128.MAX_VALUE), owner.shieldedAddress) }
                    .map { StoredNote(scope.chainId, core.noteCommitment(it), it, nullifier = core.nullifier(it)) }
                store.upsert(notes)
                assertEquals(BaseUnits.ZERO, store.totalSpendable(AssetId("utest")))
                store.setNullifierStatuses(notes.map { NullifierStatus.verifiedUnspent(it.nullifier!!) })
                assertEquals(BaseUnits(Amount128.MAX_VALUE * java.math.BigInteger.TWO), store.totalSpendable(AssetId("utest")))
                store.setNullifierStatuses(notes.map { NullifierStatus.unknown(it.nullifier!!) })
                assertEquals(BaseUnits.ZERO, store.totalSpendable(AssetId("utest")))
                store.setNullifierStatuses(notes.map { NullifierStatus.spent(it.nullifier!!) })
                store.rollbackTo(1)
                assertEquals(listOf(NoteSpendState.UNVERIFIED, NoteSpendState.UNVERIFIED), store.listTracked().map { it.state })
                assertEquals(BaseUnits.ZERO, store.totalSpendable(AssetId("utest")))
            }
        }
    }

    @Test
    fun checkpointCompareAndSetAndRollbackNeverLeaveAnOrphanCursor(): Unit = runBlocking {
        val core = ClairveilCore()
        RootSeed.fromBytes(ByteArray(32) { 2 }).use { seed ->
            core.derivePrivacyMaterial(seed).use { owner ->
                val scope = PrivacyNoteScope.auditV2("test-chain", "privacy", owner.shieldedAddress.encoded, Bytes32.from(ByteArray(32) { 1 }))
                val store = InMemoryClairveilNoteStore(); store.bindScope(scope)
                val cursor = PrivacyScanCursorV1(scope.chainId, height = 4)
                val update = ClairveilNoteStoreScanCommit(scope.chainId, privacyScanCursor = cursor, privacyScanValidationState = PrivacyScanValidationStateV2().snapshot(), scope = scope)
                store.commitScan(update)
                assertThrows(Exception::class.java) { runBlocking { store.commitScan(update) } }
                assertThrows(Exception::class.java) { runBlocking { store.commitScan(update.copy(expectedPrivacyCursor = cursor, privacyScanCursor = cursor.copy(height = 3))) } }
                assertEquals(cursor, store.readPrivacyScanCheckpoint(scope.chainId).cursor)
                store.rollbackTo(4)
                val checkpoint = store.readPrivacyScanCheckpoint(scope.chainId)
                assertNull(checkpoint.cursor); assertNull(checkpoint.validation)
            }
        }
    }
}
