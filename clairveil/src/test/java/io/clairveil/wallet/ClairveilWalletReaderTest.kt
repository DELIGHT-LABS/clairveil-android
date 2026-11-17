package io.clairveil.wallet

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanPageV2
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.StoredNote
import io.clairveil.support.V2RuntimeFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class ClairveilWalletReaderTest {
    private val asset = AssetId("uclair")
    private val unit = BigInteger.ONE.shiftLeft(64)

    @Test fun homeUsesOneRuntimeAndChecksEachNullifierOnceWithoutSignerProverOrJournal(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        f.material.use { material ->
            val home = ClairveilWalletReader.open(f.api, f.trust, material, InMemoryClairveilNoteStore(), V2NoteCipher())
            val balance = home.refreshBalance(asset)
            assertEquals(20L, balance.stateHeight)
            assertTrue(balance.cursor.height < balance.stateHeight)
            assertTrue(balance.isFullyVerified)
            assertEquals(BaseUnits(unit * 5.toBigInteger()), balance.verifiedUnspent)
            assertEquals(List(5) { asset }, balance.notes.map { it.note.assetId })
            assertNull(balance.reserved)
            assertNull(balance.available)
            assertEquals(1, f.calls.count { it.first.endsWith("/configuration") })
            val requested = f.calls.filter { it.first.endsWith("/nullifiers") }.flatMap { call ->
                val ns = JSONObject(requireNotNull(call.third)).getJSONArray("nullifiers")
                List(ns.length()) { ns.getString(it) }
            }
            assertEquals(5, requested.size)
            assertEquals(requested.distinct(), requested)
            assertTrue(f.calls.filter { it.third != null }.all { it.second == balance.stateHeight })
            assertEquals("PrivacyBalanceSnapshot(<redacted>)", balance.toString())
        }
    }

    @Test fun aNewReaderResumesPartialDiscoveryAndNeverConfusesANetworkFailureWithZero(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        f.material.use { material ->
            ClairveilReservationIndex(InMemoryClairveilNoteReservationStore(), ByteArray(32) { 7 }).use { index ->
                fun open() = ClairveilWalletReader.open(f.api, f.trust, material, store, V2NoteCipher(), index)
                val first = open().refreshBalance(asset, maxPages = 2)
                assertFalse(first.scanComplete)
                assertNull(first.available)
                assertEquals(BaseUnits(unit), first.verifiedUnspent)
                assertEquals(first.cursor, store.getPrivacyScanCursor(f.chain))
                val complete = open().refreshBalance(asset)
                assertEquals(6, f.scanIndex)
                assertTrue(complete.isFullyVerified)
                assertEquals(BaseUnits(unit * 5.toBigInteger()), complete.available)
                f.scanOverride = f.emptyPage(complete.cursor)
                val used = requireNotNull(complete.notes.first().nullifier)
                f.spent = setOf(used.toHex())
                val repaired = open().refreshBalance(asset)
                assertEquals(NoteSpendState.SPENT, repaired.notes.single { it.nullifier == used }.state)
                assertEquals(BaseUnits(unit * 4.toBigInteger()), repaired.available)
                f.failNullifiers = IllegalStateException("offline")
                val uncertain = open().refreshBalance(asset)
                assertTrue(uncertain.scanComplete)
                assertEquals(4, uncertain.unverifiedNoteCount)
                assertFalse(uncertain.isFullyVerified)
                assertEquals(BaseUnits.ZERO, uncertain.verifiedUnspent)
                assertNull(uncertain.available)
                f.failNullifiers = null
                assertEquals(repaired.available, open().refreshBalance(asset).available)
                val empty = open().refreshBalance(AssetId("another-denom"))
                assertTrue(empty.isFullyVerified)
                assertEquals(BaseUnits.ZERO, empty.available)
            }
        }
    }

    @Test fun cancellationAndWrongNetworkDoNotAdvanceTheSavedCheckpoint(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        f.material.use { material ->
            val home = ClairveilWalletReader.open(f.api, f.trust, material, store, V2NoteCipher())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { home.refreshBalance(asset, maxPages = 0) } }
            assertTrue(f.calls.isEmpty())
            val first = home.refreshBalance(asset, maxPages = 1)
            f.failNullifiers = CancellationException("screen closed")
            assertThrows(CancellationException::class.java) { runBlocking { home.refreshBalance(asset) } }
            f.observedChain = "different-chain"
            assertThrows(IllegalArgumentException::class.java) { runBlocking { home.refreshBalance(asset) } }
            assertEquals(first.cursor, store.getPrivacyScanCursor(f.chain))
        }
    }

    @Test fun databaseThatDemotesCachedUnspentOnEveryReadStillUsesFreshEvidence(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val backing = InMemoryClairveilNoteStore()
        val notes = object : ClairveilNoteStore by backing {
            override suspend fun listTracked(assetId: AssetId?): List<StoredNote> = backing.listTracked(assetId).map {
                if (it.state == NoteSpendState.VERIFIED_UNSPENT) it.copy(state = NoteSpendState.UNVERIFIED) else it
            }
        }
        f.material.use { material ->
            val home = ClairveilWalletReader.open(f.api, f.trust, material, notes, V2NoteCipher())
            val balance = home.refreshBalance(asset)
            assertTrue(balance.isFullyVerified)
            assertEquals(BaseUnits(unit * 5.toBigInteger()), balance.verifiedUnspent)
            f.scanOverride = f.emptyPage(balance.cursor)
            f.failNullifiers = IllegalStateException("no fresh evidence")
            assertFalse(home.refreshBalance(asset).isFullyVerified)
        }
    }

    @Test fun restoreCanDiscoverAllAssetsWithoutConstructingASpendingWallet(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        f.material.use { material ->
            val home = ClairveilWalletReader.open(f.api, f.trust, material, InMemoryClairveilNoteStore(), V2NoteCipher())
            assertEquals(20L, home.runtime().stateHeight)
            assertTrue(home.knownNotes().isEmpty())
            assertEquals(0, f.scanIndex)
            assertTrue(home.synchronize(maxPages = 1).hasMore)
            assertFalse(home.synchronize().hasMore)
            assertEquals(5, home.knownNotes().size)
            assertTrue(home.knownNotes(AssetId("another-asset")).isEmpty())
            assertEquals(6, f.scanIndex)
        }
    }

    @Test fun aLaterSpendEventWinsOverAnEarlierUnusedResponseAtTheSameHeight(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        val api = object : ClairveilPrivacyReadApi by f.api {
            override suspend fun getPrivacyScanAtHeight(cursor: PrivacyScanCursorV1, stateHeight: Long): PrivacyScanPageV2 {
                val page = f.api.getPrivacyScanAtHeight(cursor, stateHeight)
                if (page.hasMore) return page
                val ownedNullifier = requireNotNull(store.listTracked().first().nullifier)
                return page.copy(summaries = listOf(page.summaries.single().copy(nullifiers = listOf(ownedNullifier))))
            }
        }
        f.material.use { material ->
            val snapshot = ClairveilWalletReader.open(api, f.trust, material, store, V2NoteCipher()).refreshBalance(asset)
            assertTrue(snapshot.isFullyVerified)
            assertEquals(1, snapshot.notes.count { it.state == NoteSpendState.SPENT })
            assertEquals(BaseUnits(unit * 4.toBigInteger()), snapshot.verifiedUnspent)
        }
    }
}
