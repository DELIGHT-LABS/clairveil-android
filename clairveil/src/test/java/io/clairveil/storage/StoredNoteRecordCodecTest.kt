package io.clairveil.storage

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.note.NoteSource
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.types.Bytes32
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class StoredNoteRecordCodecTest {
    private val core = ClairveilCore()
    private val owner = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 7 }))
    private val scope = PrivacyNoteScope.auditV2("test-chain", "privacy", owner.shieldedAddress.encoded, Bytes32.from(ByteArray(32) { 1 }))
    private fun record(): StoredNote {
        val note = core.createNote(AssetId("utest"), BaseUnits(Amount128.MAX_VALUE), owner.shieldedAddress, "memo", NoteSource(19, "tx-19"))
        return StoredNote(
            scope.chainId,
            core.noteCommitment(note),
            note,
            NoteSpendState.VERIFIED_UNSPENT,
            nullifier = core.nullifier(note),
            format = ClairveilNoteFormat.AUDIT_V2
        )
    }

    @Test
    fun versionThreeRoundTripRetainsLargeNotesAndSourceButRequiresFreshUnspentEvidence() {
        val record = record()
        val encoded = StoredNoteRecordCodec.encode(record, scope)
        val restored = StoredNoteRecordCodec.decode(encoded, scope)
        assertArrayEquals(V2NoteCodec.encode(record.note), V2NoteCodec.encode(restored.note))
        assertEquals(record.commitment, restored.commitment)
        assertEquals(record.nullifier, restored.nullifier)
        assertEquals(record.note.assetId, restored.note.assetId)
        assertEquals(record.source, restored.source)
        assertEquals(record.source, restored.note.source)
        assertEquals(NoteSpendState.UNVERIFIED, restored.state)
        assertNull(restored.merklePath)
        for (word in listOf("rootSeed", "spendKey", "viewKey", "disclosureKey", "witness", "merklePath")) assertFalse(encoded.contains(word))
        val spent = record.copy(state = NoteSpendState.SPENT, spentAtHeightOrBlock = 20)
        val restoredSpent = StoredNoteRecordCodec.decode(StoredNoteRecordCodec.encode(spent, scope), scope)
        assertEquals(NoteSpendState.SPENT, restoredSpent.state)
        assertEquals(20L, restoredSpent.spentAtHeightOrBlock)
    }

    @Test
    fun differentGenesisWalletPoolAndPayloadVersionAreNeverSilentlyAdopted() {
        val encoded = StoredNoteRecordCodec.encode(record(), scope)
        val otherWallet = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 8 }))
        for (other in listOf(
            scope.copy(pool = "other"),
            scope.copy(chainId = "other-chain"),
            scope.copy(shieldedAddress = otherWallet.shieldedAddress.encoded),
            scope.copy(networkDigest = Bytes32.from(ByteArray(32) { 2 }))
        )) {
            assertEquals(
                ClairveilErrorCode.STORAGE_SCOPE_MISMATCH,
                assertThrows(ClairveilException::class.java) { StoredNoteRecordCodec.decode(encoded, other) }.code
            )
        }
        for (old in listOf("{}", JSONObject(encoded).put("version", 2).toString(), JSONObject(encoded).put("payload_version", "privacy-fixed-v1").toString())) {
            assertEquals(
                ClairveilErrorCode.STORAGE_MIGRATION_REQUIRED,
                assertThrows(ClairveilException::class.java) { StoredNoteRecordCodec.decode(old, scope) }.code
            )
        }
        assertThrows(IllegalArgumentException::class.java) { scope.copy(networkDigest = null) }
    }

    @Test
    fun corruptRowsAndMismatchedPublicMetadataFailClosed() {
        val note = record()
        val encoded = StoredNoteRecordCodec.encode(note, scope)
        for (changed in listOf(
            JSONObject(encoded).put("commitment", Bytes32.from(ByteArray(32)).toHex()),
            JSONObject(encoded).put("nullifier", Bytes32.from(ByteArray(32)).toHex()),
            JSONObject(encoded).put("asset_id", "ufake"),
            JSONObject(encoded).put("future_field", true),
            JSONObject(encoded).put("state", "false"),
            JSONObject(encoded).put("spent_height", "01"),
            JSONObject(encoded).put("note_hex", "00")
        )) {
            assertThrows(ClairveilException::class.java) { StoredNoteRecordCodec.decode(changed.toString(), scope) }
        }
        assertThrows(IllegalArgumentException::class.java) { StoredNoteRecordCodec.encode(note.copy(commitment = Bytes32.from(ByteArray(32))), scope) }
        val fieldOnly = note.copy(note = V2NoteCodec.decode(V2NoteCodec.encode(note.note)))
        val restored = StoredNoteRecordCodec.decode(StoredNoteRecordCodec.encode(fieldOnly, scope), scope)
        assertEquals(fieldOnly.note.assetId, restored.note.assetId)
    }

    @Test
    fun v2PartitionRejectsUnscopedMixedAndWrongScopeCommitsAtomically() = runSuspend {
        val store = InMemoryClairveilNoteStore()
        val record = record().copy(state = NoteSpendState.UNVERIFIED)
        assertSuspendFails { store.upsert(listOf(record)) }
        store.bindScope(scope)
        assertSuspendFails { store.commitScan(ClairveilNoteStoreScanCommit(scope.chainId, listOf(record))) }
        assertEquals(0, store.listTracked().size)
        assertSuspendFails { store.upsert(listOf(record, record.copy(commitment = Bytes32.from(ByteArray(32))))) }
        assertEquals(0, store.listTracked().size)
        store.commitScan(ClairveilNoteStoreScanCommit(scope.chainId, listOf(record), scope = scope))
        assertEquals(0, store.listSpendable(record.note.assetId).size)
        store.setNullifierStatuses(listOf(NullifierStatus.verifiedUnspent(requireNotNull(record.nullifier))))
        assertEquals(1, store.listSpendable(record.note.assetId).size)
        assertSuspendFails { store.bindScope(scope.copy(pool = "other")) }
        assertEquals(1, store.listTracked().size)
        store.markSpent(listOf(requireNotNull(record.nullifier)))
        assertEquals(0, store.listSpendable(record.note.assetId).size)
    }

    @Test
    fun unknownEvidenceDemotesCachedUnspentButCannotReviveSpent() {
        val current = record()
        val unknown = current.copy(state = NoteSpendState.UNKNOWN)
        assertEquals(NoteSpendState.UNKNOWN, NoteMergeHelper.merge(listOf(current), listOf(unknown)).single().state)
        assertEquals(NoteSpendState.SPENT, NoteMergeHelper.merge(listOf(current.copy(state = NoteSpendState.SPENT)), listOf(unknown)).single().state)
    }

    @Test fun warmRowsNeverConferAuthorityOrHideCorruptionAndPublicCopiesDropEvidence() {
        val record = record()
        val row = StoredNoteRecordCodec.encode(record, scope)
        val decoder = ScopedNoteRecordCodec(scope, capacity = 1)
        val first = decoder.decode(row, scope)
        val second = decoder.decode(JSONObject(row).put("state", "UNKNOWN").put("nullifier", JSONObject.NULL).toString(), scope)
        assertNull(second.nullifier)
        assertEquals(NoteSpendState.UNKNOWN, second.state)
        org.junit.Assert.assertSame(first.note.verifiedIdentity(), second.note.verifiedIdentity())
        first.note.recipient.spendTag.fill(0)
        assertFalse(second.note.recipient.spendTag.all { it == 0.toByte() })
        val bad = Bytes32.from(ByteArray(32))
        for ((key, value) in listOf("asset_id" to "other", "nullifier" to bad.toHex(), "commitment" to bad.toHex(), "spent_height" to "-1", "version" to "99")) {
            assertThrows(ClairveilException::class.java) { decoder.decode(JSONObject(row).put(key, value).toString(), scope) }
        }
        for (other in listOf(scope.copy(pool = "other"), scope.copy(networkDigest = Bytes32.from(ByteArray(32) { 8 })))) {
            assertThrows(ClairveilException::class.java) { decoder.decode(row, other) }
        }
        assertThrows(IllegalArgumentException::class.java) { StoredNoteRecordCodec.validate(first.copy(note = first.note.copy(randomness = java.math.BigInteger.ONE)), scope) }
        org.junit.Assert.assertNotSame(first.note.verifiedIdentity(), first.note.copy(memo = "changed").verifiedIdentity())
        val next = StoredNoteRecordCodec.encode(record(), scope)
        decoder.decode(next, scope)
        decoder.decode(row, scope)
        assertEquals(3L, decoder.payloadDecodes)
        decoder.close()
        assertThrows(IllegalStateException::class.java) { decoder.decode(row, scope) }
    }

    @Test fun sameCommitmentDoesNotAuthenticateDifferentMemoBytesOrPadding() {
        val first = record()
        val second = first.copy(note = first.note.copy(memo = "other memo"))
        val oldRow = StoredNoteRecordCodec.encode(first, scope)
        val newRow = StoredNoteRecordCodec.encode(second, scope)
        ScopedNoteRecordCodec(scope).use { codec ->
            assertEquals(first.commitment, codec.decode(oldRow, scope).commitment)
            val restored = codec.decode(newRow, scope)
            assertEquals(first.commitment, restored.commitment)
            assertEquals("other memo", restored.note.memo)
            val corrupt = JSONObject(newRow)
            corrupt.put("note_hex", corrupt.getString("note_hex").dropLast(2) + "01")
            assertThrows(ClairveilException::class.java) { codec.decode(corrupt.toString(), scope) }
            assertEquals("memo", codec.decode(oldRow, scope).note.memo)
            assertEquals(2L, codec.payloadDecodes)
        }
    }

    @Test fun aFreshScanCanSeedTheNextSessionWithoutTransferringItsSourceOrStatus() {
        val incoming = record()
        ScopedNoteRecordCodec(scope).use { codec ->
            val encoded = codec.encode(incoming, scope)
            val row = JSONObject(encoded).put("state", "UNKNOWN").put("source", JSONObject.NULL)
            val restored = codec.decode(row.toString(), scope)
            org.junit.Assert.assertSame(incoming.note.verifiedIdentity(), restored.note.verifiedIdentity())
            assertEquals(0, codec.payloadDecodes)
            assertNull(restored.source)
            assertNull(restored.note.source)
            assertNull(restored.merklePath)
            assertEquals(NoteSpendState.UNKNOWN, restored.state)
            assertThrows(IllegalArgumentException::class.java) { codec.encode(incoming.copy(nullifier = Bytes32.from(ByteArray(32))), scope) }
        }
    }

    private suspend fun assertSuspendFails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: IllegalArgumentException) { failed = true }
        check(failed) { "Expected partition validation failure" }
    }
    private fun runSuspend(block: suspend () -> Unit) {
        var result: Result<Unit>? = null
        block.startCoroutine(object : Continuation<Unit> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<Unit>) { result = value }
        })
        checkNotNull(result).getOrThrow()
    }
}
