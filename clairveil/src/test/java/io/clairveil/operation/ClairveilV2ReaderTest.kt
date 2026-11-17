package io.clairveil.operation

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.asValidatedAfter
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNoteRecordCodec
import io.clairveil.support.V2RuntimeFixture
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.util.concurrent.CancellationException

class ClairveilV2ReaderTest {
    @Test
    fun closedMaterialCannotSilentlySkipNotesOrAdvanceTheScan(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        f.material.close()
        assertThrows(IllegalStateException::class.java) { runBlocking { reader(f, store).synchronize(f.material) } }
        assertNull(store.getPrivacyScanCursor(f.chain))
        assertTrue(f.calls.isEmpty())
    }

    @Test
    fun unknownAssetFieldCanBeFilteredAndResolvedWithoutHardcodedChainDenoms(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        val asset = io.clairveil.core.asset.AssetId("utest-asset")
        val core = ClairveilCore()
        val note = core.createNote(asset, io.clairveil.core.amount.BaseUnits.of(123), f.material.shieldedAddress)
        val encrypted = V2NoteCipher().encryptDeposit(note, f.material)
        val page = f.page(0).put("has_more", false)
        page.getJSONArray("outputs").getJSONObject(0)
            .put("commitment", org.bouncycastle.util.encoders.Base64.toBase64String(core.noteCommitment(note).toByteArray()))
            .put("encrypted_note", org.bouncycastle.util.encoders.Base64.toBase64String(encrypted.envelope.toByteArray()))
        f.scanOverride = page.toString()
        reader(f, store).synchronize(f.material)
        assertTrue(store.listTracked().single().note.assetId.value.startsWith("field:"))
        assertEquals(asset, reader(f, store).inventory(f.material, asset).available.single().note.assetId)
        assertTrue(reader(f, store).inventory(f.material, io.clairveil.core.asset.AssetId("another-asset")).tracked.isEmpty())
    }

    private fun reader(f: V2RuntimeFixture, store: io.clairveil.storage.ClairveilNoteStore) = ClairveilV2Reader(f.trust, f.api, store, V2NoteCipher(), ClairveilV2RuntimeLoader(f.api, f.trust))

    @Test
    fun failedAtomicCommitCannotPublishNotesOrAdvanceCursor(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        val failing = object : io.clairveil.storage.ClairveilNoteStore by store {
            override suspend fun commitScan(update: io.clairveil.storage.ClairveilNoteStoreScanCommit) { error("transaction rolled back") }
        }
        assertThrows(Exception::class.java) { runBlocking { reader(f, failing).synchronize(f.material) } }
        assertTrue(store.listTracked().isEmpty())
        assertNull(store.getPrivacyScanCursor(f.chain))
        assertNull(store.readPrivacyScanCheckpoint(f.chain).validation)
    }

    @Test
    fun duplicateMissingAndNonbooleanUnspentResponsesRemainUnavailable(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        reader(f, store).synchronize(f.material)
        val n = store.listTracked().first().nullifier!!.toHex()
        for (response in listOf(
            "{\"statuses\":[{\"nullifier\":\"$n\",\"used\":false},{\"nullifier\":\"$n\",\"used\":false}]}",
            "{\"statuses\":[{\"nullifier\":\"$n\",\"used\":\"false\"}]}",
            "{\"statuses\":[{\"nullifier\":\"$n\"}]}"
        )) {
            f.nullifierResponse = response
            assertTrue(reader(f, store).inventory(f.material).available.isEmpty())
        }
        f.nullifierResponse = null
        assertEquals(5, reader(f, store).inventory(f.material).available.size)
    }

    @Test
    fun checkpointBytesAreOwnedAndHistoricalKeysRemainReadableAfterRotationOrHalt(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        reader(f, store).synchronize(f.material, maxPages = 2)
        store.readPrivacyScanCheckpoint(f.chain).validation!!.pendingOutputs.single().ciphertext.fill(0)
        f.recordIndex = 1
        f.scheduleOverride = JSONObject(f.record().getJSONObject("schedule").toString()).put("halted", true).toString()
        reader(f, store).synchronize(f.material)
        assertEquals(5, store.listTracked().size)
    }

    @Test
    fun goDepositSplitTransferBatchAndWithdrawRecoverAfterEveryRestartWithoutPartialBalances(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        val expectedCounts = listOf(1, 1, 3, 3, 5, 5)
        for (page in 0..5) {
            val result = reader(f, store).synchronize(f.material, maxPages = 1)
            assertEquals(page != 5, result.hasMore)
            assertEquals(expectedCounts[page], store.listTracked().size)
            assertTrue(store.listTracked().all { it.note.amount.value == BigInteger.ONE.shiftLeft(64) && it.format == ClairveilNoteFormat.AUDIT_V2 })
            assertEquals(if (page == 1 || page == 3) 1 else 0, store.readPrivacyScanCheckpoint(f.chain).validation!!.pendingOutputs.size)
        }
        assertEquals(5, reader(f, store).inventory(f.material).available.size)
        assertTrue(f.calls.filter { it.third != null }.all { it.second == 20L })
    }

    @Test
    fun emptyIncrementalScanRepairsSpentNotesAndFailedChecksCannotRestoreSpendability(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        reader(f, store).synchronize(f.material)
        val used = store.listTracked().first().nullifier!!
        f.spent = setOf(used.toHex())
        f.scanOverride = f.emptyPage(store.getPrivacyScanCursor(f.chain)!!)
        val result = reader(f, store).synchronize(f.material)
        assertEquals(0, result.events)
        assertEquals(NoteSpendState.SPENT, store.listTracked().first { it.nullifier == used }.state)
        f.failNullifiers = IllegalStateException("offline")
        assertTrue(reader(f, store).inventory(f.material).available.isEmpty())
        assertEquals(1, store.listTracked().count { it.state == NoteSpendState.SPENT })
        f.failNullifiers = null
        f.nullifierResponse = "{}"
        assertTrue(reader(f, store).inventory(f.material).available.isEmpty())
    }

    @Test
    fun malformedSecondFragmentCannotAdvanceOrDiscardAnExistingCheckpoint(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        reader(f, store).synchronize(f.material, maxPages = 2)
        val before = store.readPrivacyScanCheckpoint(f.chain)
        val changed = f.page(2)
        changed.getJSONArray("outputs").getJSONObject(0).put("audit_disclosure_payload", "AA==")
        f.scanOverride = changed.toString()
        assertThrows(Exception::class.java) { runBlocking { reader(f, store).synchronize(f.material) } }
        assertEquals(before.cursor, store.getPrivacyScanCursor(f.chain))
        assertEquals(1, store.readPrivacyScanCheckpoint(f.chain).validation!!.pendingOutputs.size)
        assertEquals(1, store.listTracked().size)
        f.scanOverride = null
        reader(f, store).synchronize(f.material)
        assertEquals(5, store.listTracked().size)
    }

    @Test
    fun corruptionInPendingCheckpointIsRejectedInsteadOfRewindingOrTrustingIt(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        reader(f, store).synchronize(f.material, maxPages = 2)
        val checkpoint = store.readPrivacyScanCheckpoint(f.chain)
        val corrupt = checkpoint.validation!!.copy(pendingOutputs = emptyList())
        store.commitScan(
            io.clairveil.storage.ClairveilNoteStoreScanCommit(
                f.chain,
                privacyScanCursor = checkpoint.cursor,
                expectedPrivacyCursor = checkpoint.cursor,
                privacyScanValidationState = corrupt,
                scope = PrivacyNoteScope.auditV2(f.chain, "privacy", f.material.shieldedAddress.encoded, f.trust.networkNonce)
            )
        )
        val scanCalls = f.calls.count { it.first.endsWith("/privacy_scan") }
        assertThrows(Exception::class.java) { runBlocking { reader(f, store).synchronize(f.material) } }
        assertEquals(scanCalls, f.calls.count { it.first.endsWith("/privacy_scan") })
    }

    @Test
    fun wrongWalletBehindNodeOrCanceledNullifierQueryCannotAdvanceCursor(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val store = InMemoryClairveilNoteStore()
        reader(f, store).synchronize(f.material, maxPages = 1)
        val cursor = store.getPrivacyScanCursor(f.chain)
        val wrong = ClairveilCore().derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 4 }))
        assertThrows(Exception::class.java) { runBlocking { reader(f, store).synchronize(wrong) } }
        f.failNullifiers = CancellationException("cancelled")
        assertThrows(CancellationException::class.java) { runBlocking { reader(f, store).synchronize(f.material) } }
        assertEquals(cursor, store.getPrivacyScanCursor(f.chain))
        f.configuration = JSONObject(f.configuration).put("state_height", "1").toString()
        assertThrows(Exception::class.java) { runBlocking { reader(f, store).synchronize(f.material) } }
        assertEquals(cursor, store.getPrivacyScanCursor(f.chain))
    }

    @Test
    fun storedRowsReloadAsUnverifiedAndInventoryRechecksWithoutGenesisReplay(): Unit = runBlocking {
        val f = V2RuntimeFixture(); val original = InMemoryClairveilNoteStore()
        reader(f, original).synchronize(f.material)
        val scope = PrivacyNoteScope.auditV2(f.chain, "privacy", f.material.shieldedAddress.encoded, f.trust.networkNonce)
        val reloaded = InMemoryClairveilNoteStore(); reloaded.bindScope(scope)
        val rows = original.listTracked().map { StoredNoteRecordCodec.decode(StoredNoteRecordCodec.encode(it, scope), scope) }
        assertTrue(rows.all { it.state == NoteSpendState.UNVERIFIED })
        reloaded.upsert(rows)
        val before = f.calls.count { it.first.endsWith("/privacy_scan") }
        assertEquals(5, reader(f, reloaded).inventory(f.material).available.size)
        assertEquals(before, f.calls.count { it.first.endsWith("/privacy_scan") })
    }

    @Test
    fun explicitV2ProfileCannotBeDecodedAsLegacyAndValidatedBytesAreDetached(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val cursor = PrivacyScanCursorV1(f.chain)
        val raw = f.api.getPrivacyScanAtHeight(cursor, 20)
        val validated = raw.asValidatedAfter(cursor)
        raw.outputs.single().encryptedNote.fill(0)
        assertTrue(validated.rawOutputs.single().encryptedNote.any { it != 0.toByte() })
        assertThrows(Exception::class.java) { runBlocking { reader(f, InMemoryClairveilNoteStore()).synchronize(f.material, maxPages = 0) } }
    }
}
