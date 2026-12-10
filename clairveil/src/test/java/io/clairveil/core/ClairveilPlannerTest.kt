package io.clairveil.core

import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.planning.BatchInputSelector
import io.clairveil.core.planning.ClairveilPlanner
import io.clairveil.core.planning.JoinSplitInputs
import io.clairveil.core.planning.TransferPlanAction
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.core.types.Bytes32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClairveilPlannerTest {
    @Test
    fun planningRetainsZeroMergeAndExactWithdrawalRulesWithoutAChainDependency() {
        val core = ClairveilCore()
        RootSeed.fromBytes(ByteArray(32) { 1 }).use { seed ->
            core.derivePrivacyMaterial(seed).use { owner ->
                val asset = AssetId("utest")
                fun note(amount: Long): SpendableNote {
                    val n = core.createNote(asset, BaseUnits.of(amount), owner.shieldedAddress)
                    val root = Bytes32.from(ByteArray(32))
                    return SpendableNote(n, core.noteCommitment(n), MerklePath(root, emptyList(), 0), core.nullifier(n))
                }
                assertTrue(ClairveilPlanner.needsZeroDummy(listOf(note(10)), asset, BaseUnits.of(7)))
                val pair = listOf(note(10), note(0))
                val single = listOf(note(10))
                val target = BaseUnits.of(7)
                val amounts = single.map { it.note.amount }
                val transferPreview = ClairveilPlanner.previewPreparation(amounts, target, forWithdrawal = false)
                val withdrawPreview = ClairveilPlanner.previewPreparation(amounts, target, forWithdrawal = true)
                assertEquals(listOf(TransferPlanAction.PREPARE_DUMMY), transferPreview)
                assertEquals(listOf(TransferPlanAction.PREPARE_DUMMY, TransferPlanAction.FINAL_TRANSFER), withdrawPreview)
                assertEquals(ClairveilPlanner.planTransferPreparationActions(single, asset, target), transferPreview)
                assertEquals(ClairveilPlanner.planWithdrawPreparationActions(single, asset, target), withdrawPreview)
                assertTrue(ClairveilPlanner.previewPreparation(amounts, BaseUnits.of(10), forWithdrawal = true).isEmpty())
                assertThrows(Exception::class.java) { ClairveilPlanner.previewPreparation(amounts, BaseUnits.of(11), forWithdrawal = false) }
                val final = ClairveilPlanner.planTransferStep(pair, TransferRecipient(owner.shieldedAddress, asset, BaseUnits.of(7)), owner.shieldedAddress)
                assertEquals(TransferPlanAction.FINAL_TRANSFER, final.action)
                assertEquals(BaseUnits.of(3), final.change!!.amount)
                val merge = ClairveilPlanner.planTransferStep(listOf(note(2), note(3), note(4)), TransferRecipient(owner.shieldedAddress, asset, BaseUnits.of(9)), owner.shieldedAddress)
                assertEquals(TransferPlanAction.SELF_MERGE, merge.action)
                assertEquals(owner.shieldedAddress, merge.recipients.single().address)
                assertEquals(null, ClairveilPlanner.findExactWithdrawNote(pair, asset, BaseUnits.of(7)))
                assertEquals(BaseUnits.of(10), ClairveilPlanner.findExactWithdrawNote(pair, asset, BaseUnits.of(10))!!.note.amount)
                val inventory = listOf(note(100), note(9), note(6), note(4))
                assertEquals(listOf(BaseUnits.of(6), BaseUnits.of(4)), BatchInputSelector.select(inventory, BaseUnits.of(10), allowChange = false).map { it.note.amount })
                assertThrows(Exception::class.java) { BatchInputSelector.select(inventory, BaseUnits.of(7), allowChange = false) }
                assertThrows(Exception::class.java) { ClairveilPlanner.selectTransferInputs(inventory, asset, BaseUnits.of(120)) }
            }
        }
    }

    @Test fun sortedPairSelectionMatchesExhaustiveSearchAndHandlesLargeWallets() {
        val random = kotlin.random.Random(7)
        repeat(500) {
            val values = List(random.nextInt(2, 15)) { random.nextLong(1, 30) }.sorted()
            val target = random.nextLong(1, values.sum() + 1)
            val sums = values.flatMapIndexed { i, a -> values.drop(i + 1).map { b -> a + b } }
            val smallest = sums.filter { it >= target }.minOrNull()
            val found = requireNotNull(JoinSplitInputs.select(values.map(BaseUnits::of), BaseUnits.of(target)))
            assertTrue(found.first != found.second)
            assertEquals(smallest != null, found.final)
            assertEquals(smallest ?: sums.max(), values[found.first] + values[found.second])
        }
        val many = List(12_000) { BaseUnits.of(1) }
        assertFalse(requireNotNull(JoinSplitInputs.select(many, BaseUnits.of(3))).final)
    }

    @Test fun fragmentedNotesAreBoundedByInventoryUnlessTheCallerSetsALimit() {
        val notes = List(8) { BaseUnits.of(1) }
        val target = BaseUnits.of(8)
        val merges = List(6) { TransferPlanAction.SELF_MERGE }
        for (withdraw in listOf(false, true)) {
            val expected = if (withdraw) merges + TransferPlanAction.FINAL_TRANSFER else merges
            assertEquals(expected, ClairveilPlanner.previewPreparation(notes, target, withdraw))
            assertEquals(expected, ClairveilPlanner.previewPreparation(notes, target, withdraw, maxSteps = 7))
            val limit = assertThrows(ClairveilException::class.java) {
                ClairveilPlanner.previewPreparation(notes, target, withdraw, maxSteps = 6)
            }
            assertEquals(ClairveilErrorCode.INVALID_PAYLOAD, limit.code)
        }
        val fragmented = List(4096) { BaseUnits.of(1) }
        assertEquals(4094, ClairveilPlanner.previewPreparation(fragmented, BaseUnits.of(4096), false).size)
    }

    @Test fun previewMustKeepTheRequiredMergeOutputAndRespectProofAmountLimits() {
        val max = BaseUnits(Amount128.MAX_VALUE)
        val half = BaseUnits(Amount128.MAX_VALUE.shiftRight(1))
        // The required merged note is MAX-1: skip the 2 that would overflow and finish with the 1.
        assertEquals(
            listOf(TransferPlanAction.SELF_MERGE, TransferPlanAction.FINAL_TRANSFER),
            ClairveilPlanner.previewPreparation(listOf(half, half, BaseUnits.of(2), BaseUnits.of(1)), max, true)
        )
        val unit = java.math.BigInteger.ONE.shiftLeft(124)
        val notes = listOf(3L, 3L, 4L, 4L, 4L, 9L).map { BaseUnits(unit * it.toBigInteger()) }
        // 9+4 is the first merge; its 13-unit output cannot fit with even the smallest remaining note.
        val stranded = assertThrows(ClairveilException::class.java) {
            ClairveilPlanner.previewPreparation(notes, BaseUnits(unit * 14.toBigInteger()), true)
        }
        assertEquals(ClairveilErrorCode.INVALID_AMOUNT, stranded.code)
    }

    @Test
    fun overflowingPairsAreSkippedWithoutCappingTheWalletInventory() {
        val core = ClairveilCore()
        RootSeed.fromBytes(ByteArray(32) { 1 }).use { seed ->
            core.derivePrivacyMaterial(seed).use { owner ->
                val asset = AssetId("utest")
                fun note(value: BaseUnits): SpendableNote {
                    val n = core.createNote(asset, value, owner.shieldedAddress)
                    return SpendableNote(n, core.noteCommitment(n), MerklePath(Bytes32.from(ByteArray(32)), emptyList(), 0), core.nullifier(n))
                }
                val max = BaseUnits(Amount128.MAX_VALUE)
                val selection = ClairveilPlanner.selectTransferInputs(listOf(note(max), note(max - BaseUnits.of(1)), note(BaseUnits.of(1))), asset, max)
                assertEquals(max, selection.total); assertEquals(2, selection.inputs.size); assertTrue(selection.isFinal)
                val missingHelper = ClairveilPlanner.selectTransferInputs(listOf(note(max), note(BaseUnits.of(1))), asset, max)
                assertFalse(missingHelper.isFinal); assertTrue(missingHelper.needsZeroDummy)
            }
        }
    }
}
