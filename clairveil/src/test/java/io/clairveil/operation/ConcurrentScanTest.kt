package io.clairveil.operation

import io.clairveil.core.asset.AssetId
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.types.Bytes32
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.support.V2RuntimeFixture
import io.clairveil.wallet.ClairveilWalletReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConcurrentScanTest {
    @Test fun activeAndRestoredReadersRejectAReplacedBlockBeforeUsingItsCursor(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        var marker = 1
        f.blockResponse = {
            val hash = org.bouncycastle.util.encoders.Base64.toBase64String(ByteArray(32) { marker.toByte() })
            """{"block_id":{"hash":"$hash"},"sdk_block":{"header":{"height":"20","chain_id":"${f.chain}"}}}"""
        }
        f.material.use { material ->
            fun open() = ClairveilWalletReader.open(f.api, f.trust, material, store, V2NoteCipher())
            val initial = open()
            initial.synchronize(maxPages = 1)
            val before = store.readScanVersion(f.chain)
            val pages = f.scanIndex
            marker = 2
            for (reader in listOf(initial, open())) {
                val fork = assertThrows(ClairveilException::class.java) { runBlocking { reader.refreshBalance(AssetId("uclair")) } }
                assertEquals(ClairveilErrorCode.INVALID_CURSOR, fork.code)
            }
            assertEquals(pages, f.scanIndex)
            assertEquals(before.revision, store.readScanVersion(f.chain).revision)
            store.rollbackTo(0)
            assertTrue(store.readScanVersion(f.chain).revision > before.revision)
            f.scanIndex = 0
            assertTrue(open().refreshBalance(AssetId("uclair")).isFullyVerified)
        }
    }

    @Test fun closingTheAccountDuringNullifierIoCannotCommitEvenAnEmptyPage(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        val asset = AssetId("uclair")
        f.material.use { material ->
            fun open(api: ClairveilPrivacyReadApi) = ClairveilWalletReader.open(api, f.trust, material, store, V2NoteCipher())
            val first = open(f.api).refreshBalance(asset)
            val before = store.readScanVersion(f.chain)
            val tracked = store.listTracked().mapNotNull { row -> row.nullifier?.let { it to row.state } }.toMap()
            assertTrue(tracked.isNotEmpty())
            f.scanOverride = f.emptyPage(first.cursor)
            var queried = false
            val reader = open(object : ClairveilPrivacyReadApi by f.api {
                override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
                    assertEquals(tracked.keys, nullifiers.toSet())
                    queried = true
                    material.close()
                    return nullifiers.map(NullifierStatus::spent)
                }
            })
            assertThrows(IllegalStateException::class.java) { runBlocking { reader.refreshBalance(asset) } }
            assertTrue(queried)
            val after = store.readScanVersion(f.chain)
            assertEquals(before.revision, after.revision)
            assertEquals(before.checkpoint.cursor, after.checkpoint.cursor)
            assertEquals(tracked, store.listTracked().mapNotNull { row -> row.nullifier?.let { it to row.state } }.toMap())
        }
    }

    @Test fun staleEmptyPageCannotOverwriteAnotherReadersSpentEvidenceAtIdenticalCursor(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val store = InMemoryClairveilNoteStore()
        val asset = AssetId("uclair")
        f.material.use { material ->
            fun open(api: ClairveilPrivacyReadApi) = ClairveilWalletReader.open(api, f.trust, material, store, V2NoteCipher())
            val home = open(f.api)
            val first = home.refreshBalance(asset)
            f.scanOverride = f.emptyPage(first.cursor)
            val asked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow = open(object : ClairveilPrivacyReadApi by f.api {
                override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
                    asked.complete(Unit)
                    release.await()
                    return nullifiers.map(NullifierStatus::verifiedUnspent)
                }
            })
            val stale = async { runCatching { slow.refreshBalance(asset) } }
            asked.await()
            val used = requireNotNull(first.notes.first().nullifier)
            f.spent = setOf(used.toHex())
            val current = home.refreshBalance(asset)
            assertEquals(first.cursor, current.cursor)
            release.complete(Unit)
            assertTrue(stale.await().isFailure)
            assertEquals(NoteSpendState.SPENT, store.listTracked().single { it.nullifier == used }.state)
        }
    }
}
