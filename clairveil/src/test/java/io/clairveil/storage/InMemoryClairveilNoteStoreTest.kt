package io.clairveil.storage

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.NullifierStatus
import io.clairveil.core.PrivacyScanCursorV1
import io.clairveil.core.RootSeed
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class InMemoryClairveilNoteStoreTest {
    private val core = ClairveilCore()

    @Test
    fun upsertAndMarkSpent() = runSuspend {
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(32) { it.toByte() }),
            context = "test-chain"
        )
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(5), material.shieldedAddress)
        val nullifier = core.nullifier(note, material)
        val store = InMemoryClairveilNoteStore()
        val stored = StoredNote(
            chainId = "test-chain",
            commitment = core.noteCommitment(note),
            note = note,
            nullifier = nullifier
        )

        store.upsert(listOf(stored))
        assertEquals(0, store.listSpendable(AssetId("uclair")).size)

        store.setNullifierStatuses(listOf(NullifierStatus.verifiedUnspent(nullifier)))
        assertEquals(1, store.listSpendable(AssetId("uclair")).size)

        store.markSpent(listOf(nullifier))
        assertEquals(0, store.listSpendable(AssetId("uclair")).size)
    }

    @Test
    fun unknownNullifierStatusIsExcludedFromSpendableNotes() = runSuspend {
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(32) { it.toByte() }),
            context = "test-chain"
        )
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(5), material.shieldedAddress)
        val nullifier = core.nullifier(note, material)
        val store = InMemoryClairveilNoteStore()

        store.upsert(
            listOf(
                StoredNote(
                    chainId = "test-chain",
                    commitment = core.noteCommitment(note),
                    note = note,
                    nullifier = nullifier
                )
            )
        )
        store.setNullifierStatuses(listOf(NullifierStatus.unknown(nullifier)))

        assertEquals(0, store.listSpendable(AssetId("uclair")).size)
    }

    @Test
    fun serializerRoundTripsNote() {
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(32) { (it + 1).toByte() }),
            context = "test-chain"
        )
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(9), material.shieldedAddress)

        val encoded = StoredNoteSerializer.serializeNote(note)
        val decoded = StoredNoteSerializer.deserializeNote(encoded)

        assertEquals(note, decoded)
    }

    @Test
    fun privacyScanCursorPreservesOutputIndex() = runSuspend {
        val store = InMemoryClairveilNoteStore()
        val cursor = PrivacyScanCursorV1(
            chainId = "test-chain",
            height = 12,
            globalSequence = 8,
            outputIndex = 3,
            outputLimit = 32,
            eventLimit = 16,
            maxEncodedBytes = 4096,
            eventTypes = listOf("deposit", "batch_transfer")
        )

        store.setPrivacyScanCursor("test-chain", cursor)

        assertEquals(cursor, store.getPrivacyScanCursor("test-chain"))
        assertEquals(null, store.getCursor("test-chain"))
    }

    @Suppress("UNUSED_PARAMETER")
    private fun unused(bytes32: Bytes32) = Unit
}

private fun runSuspend(block: suspend () -> Unit) {
    var failure: Throwable? = null
    var completed = false
    block.startCoroutine(
        Continuation(EmptyCoroutineContext) { outcome ->
            completed = true
            failure = outcome.exceptionOrNull()
        }
    )
    check(completed) { "Suspend test did not complete synchronously" }
    failure?.let { throw it }
}
