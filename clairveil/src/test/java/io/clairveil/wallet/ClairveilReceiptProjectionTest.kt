package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.types.Bytes32
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.support.V2RuntimeFixture
import io.clairveil.wallet.ClairveilReceiptProjection.Note
import io.clairveil.wallet.ClairveilReceiptProjection.WalletView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClairveilReceiptProjectionTest {
    private val scope = "network/account/asset"
    private val input = Note("input", "spent-input", NoteSpendState.SPENT, 3L)
    private val change = Note("change", "change-nullifier", NoteSpendState.SPENT, 8L)
    private val reserved = Note("self", "self-nullifier", NoteSpendState.VERIFIED_UNSPENT, 8L)

    @Test fun exactInputsAndOwnedOutputsMatterButNotAvailabilityOfTheOutputs() {
        val projection = view(listOf(input, change, reserved), spent = setOf("not-tracked"))
        assertTrue(projection.isReflected(scope, 8L, setOf("spent-input", "not-tracked"), setOf("change", "self")))
        assertTrue(projection.isReflected(scope, 8L, setOf("spent-input"), emptySet()))
        assertFalse(projection.isReflected(scope, 8L, setOf("missing-input"), emptySet()))
        assertFalse(projection.isReflected(scope, 8L, setOf("spent-input"), setOf("missing-output")))
        assertFalse(projection.isReflected(scope, 9L, setOf("spent-input"), setOf("change")))
        assertFalse(projection.isReflected(scope, 8L, setOf("spent-input"), setOf("input")))
    }

    @Test fun verifiedHeightAndKnownAvailabilityAreRequiredEvenWithNoOwnedEffects() {
        val empty = view(emptyList())
        for (height in listOf(null, 0L, -1L, 10L)) {
            assertFalse(empty.isReflected(scope, height, emptySet(), emptySet()))
        }
        assertFalse(view(emptyList(), height = null).isReflected(scope, 8L, emptySet(), emptySet()))
        assertFalse(view(emptyList(), available = null).isReflected(scope, 8L, emptySet(), emptySet()))
        assertFalse(empty.isReflected("network/other-account/asset", 8L, emptySet(), emptySet()))
        assertTrue(empty.isReflected(scope, 8L, emptySet(), emptySet()))
    }

    @Test fun explicitSpentDoesNotOverrideContradictoryTrackedEvidence() {
        for (state in listOf(NoteSpendState.VERIFIED_UNSPENT, NoteSpendState.UNVERIFIED, NoteSpendState.UNKNOWN)) {
            val contradicted = view(listOf(input.copy(state = state)), spent = setOf("spent-input"))
            assertFalse(contradicted.isReflected(scope, 8L, setOf("spent-input"), emptySet()))
        }
        val conflicting = view(listOf(input, input.copy(commitment = "different-input")))
        assertFalse(conflicting.isReflected(scope, 8L, setOf("spent-input"), emptySet()))
        val outputStillUnspent = view(listOf(reserved), spent = setOf("self-nullifier"))
        assertFalse(outputStillUnspent.isReflected(scope, 8L, emptySet(), setOf("self")))
    }

    @Test fun conflictingOrIncompleteOutputOriginsDoNotMatch() {
        val variants = listOf(
            listOf(change.copy(originHeight = null)),
            listOf(change.copy(nullifier = null)),
            listOf(change.copy(state = NoteSpendState.UNKNOWN)),
            listOf(change, change.copy(originHeight = 9L)),
            listOf(change.copy(originHeight = 9L), change),
            listOf(change, change.copy(nullifier = "another-nullifier")),
            listOf(change, change.copy(commitment = "another-commitment")),
            listOf(change, change)
        )
        for (tracked in variants) assertFalse(view(tracked).isReflected(scope, 8L, emptySet(), setOf("change")))
    }

    @Test fun availableNotesMustNotContradictTrackedOrSpentEvidence() {
        val tracked = listOf(input, change, reserved)
        val variants = listOf(
            listOf(reserved.copy(commitment = "untracked", nullifier = "untracked-nullifier")),
            listOf(input.copy(state = NoteSpendState.VERIFIED_UNSPENT)),
            listOf(change.copy(state = NoteSpendState.VERIFIED_UNSPENT)),
            listOf(reserved.copy(originHeight = 9L)),
            listOf(reserved.copy(nullifier = "other-nullifier")),
            listOf(reserved.copy(state = NoteSpendState.UNKNOWN)),
            listOf(reserved.copy(nullifier = "spent-elsewhere")),
            listOf(reserved, reserved)
        )
        for (available in variants) {
            val contradicted = view(tracked, available, spent = setOf("spent-elsewhere"))
            assertFalse(contradicted.isReflected(scope, 8L, setOf("spent-input"), setOf("self")))
        }
        assertTrue(view(tracked, listOf(reserved)).isReflected(scope, 8L, setOf("spent-input"), setOf("self")))
    }

    @Test fun scopedSdkSnapshotObservesSpentOutputsWithoutAnotherScan(): Unit = runBlocking {
        val fixture = V2RuntimeFixture()
        val asset = AssetId("uclair")
        val notes = InMemoryClairveilNoteStore()
        fixture.material.use { material ->
            ClairveilReservationIndex(InMemoryClairveilNoteReservationStore(), ByteArray(32) { 7 }).use { index ->
                val reader = ClairveilWalletReader.open(fixture.api, fixture.trust, material, notes, V2NoteCipher(), index)
                val before = reader.refreshBalance(asset)
                val output = before.notes.first()
                val height = requireNotNull(output.source?.height)
                fixture.scanOverride = fixture.emptyPage(before.cursor)
                fixture.spent = setOf(requireNotNull(output.nullifier).toHex())
                val after = reader.refreshBalance(asset)
                assertEquals(NoteSpendState.SPENT, after.notes.first { it.commitment == output.commitment }.state)
                assertFalse(requireNotNull(after.availableNotes).any { it.commitment == output.commitment })

                val requests = fixture.calls.size
                val key = PrivacyNoteScope.auditV2(fixture.chain, "privacy", material.shieldedAddress.encoded, fixture.trust.networkNonce)
                val projection = ClairveilReceiptProjection.walletView(after)
                fun reflected(owner: PrivacyNoteScope = key, denom: AssetId = asset) =
                    projection.isReflected(owner to denom, height, emptySet(), setOf(output.commitment))
                assertTrue(reflected())
                assertFalse(reflected(owner = key.copy(shieldedAddress = "another-account")))
                assertFalse(reflected(owner = key.copy(chainId = "another-network")))
                assertFalse(reflected(owner = key.copy(pool = "another-pool")))
                assertFalse(reflected(owner = key.copy(networkDigest = Bytes32.fromHex("ab".repeat(32)))))
                assertFalse(reflected(denom = AssetId("another-asset")))
                assertEquals(requests, fixture.calls.size)

                val withoutIndex = ClairveilWalletReader.open(fixture.api, fixture.trust, material, notes, V2NoteCipher()).refreshBalance(asset)
                assertTrue(withoutIndex.isFullyVerified)
                assertFalse(ClairveilReceiptProjection.walletView(withoutIndex).isReflected(key to asset, height, emptySet(), setOf(output.commitment)))
            }
        }
    }

    private fun view(
        tracked: List<Note<String>>,
        available: List<Note<String>>? = emptyList(),
        spent: Set<String> = emptySet(),
        height: Long? = 9L
    ) = WalletView(scope, height, available, tracked, spent)
}
