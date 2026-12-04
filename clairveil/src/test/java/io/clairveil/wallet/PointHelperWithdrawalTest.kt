package io.clairveil.wallet

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.types.Bytes32
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.storage.NoteSpendState
import io.clairveil.support.RealWalletFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class PointHelperWithdrawalTest {
    @Test fun confirmedReceiptToVerifiedWithdrawIsPointOnlyEvenOnAReopenedWallet(): Unit = runBlocking {
        for (legacy in listOf(true, false)) fixture { h ->
            h.seed(legacy = legacy)
            val tracked = h.notes.listTracked().map { requireNotNull(it.nullifier) }.toSet()
            val selected = listOf(requireNotNull(h.primary.nullifier))
            val recovered = selected + requireNotNull(h.change.nullifier)
            if (!legacy) assertTrue(recovered.none { it in tracked })
            val effects = if (legacy) h.legacyEffects else h.effects
            val wallet = h.reopen()
            val start = System.nanoTime()
            var observed = 0L
            val next = wallet.prepareAfterHelper(effects, h.receipt.txHash, h.receipt) {
                observed = System.nanoTime()
                h.prepare(this)
            }
            val ready = System.nanoTime()
            requireNotNull(next).use {
                assertEquals(ClairveilTransactionAction.WITHDRAW, it.action)
                assertEquals(selected, it.proof.intent.nullifiers)
                assertEquals(h.root, it.proof.intent.merkleRoot)
                assertEquals(h.amount, requireNotNull(it.details.publicAmount).toBaseUnits())
            }
            val requests = h.nullifierRequests
            val full = requests.count { it.ids.toSet() == tracked }
            assertEquals(if (legacy) 1 else 0, h.scanHeights.size)
            assertEquals(if (legacy) 1 else 0, full)
            assertEquals(3, requests.count { it.ids == selected })
            if (!legacy) {
                val helper = h.effects.inputs
                assertEquals(6, requests.size)
                assertEquals(1, requests.count { it.ids == helper && it.height == h.receiptHeight - 1 })
                assertEquals(1, requests.count { it.ids == helper && it.height == h.receiptHeight })
                assertEquals(1, requests.count { it.ids == recovered && it.height == h.head })
                assertFalse(requests.any { request -> request.ids.any { it in helper } && request.ids.any { it in recovered } })
                assertTrue(h.treeHeights.containsAll(listOf(h.receiptHeight - 1, h.receiptHeight, h.head)))
                assertEquals(1, h.pathRequests.count { it.height == h.receiptHeight && it.ids == h.effects.outputs })
                assertTrue(h.pathRequests.filter { it.height == h.head }.all { it.ids == listOf(h.primary.commitment) })
                assertNull(h.notes.getPrivacyScanCursor(h.scope.chainId))
            }
            assertEquals(1, h.withdrawalProofRequests)
            assertEquals(0, h.broadcasts)
            println("receipt-to-withdraw legacy=$legacy scans=${h.scanHeights.size} full=$full nullifier_batches=${requests.size} receipt_to_projection_ms=${(observed - start) / 1_000_000} projection_to_proof_ms=${(ready - observed) / 1_000_000}")
        }
    }

    @Test fun aZeroHelperChecksAnUnverifiedCachedCompanionByPointAndExportsEncryptedEffects(): Unit = runBlocking {
        fixture { h ->
            h.seed(companionState = NoteSpendState.UNVERIFIED)
            val effects = h.zeroHelper()
            val selected = h.f.inputs.map { requireNotNull(it.nullifier) }
            assertEquals(NoteSpendState.UNVERIFIED, h.notes.listTracked().single { it.commitment == h.primary.commitment }.state)
            val next = h.reopen(split = true).prepareAfterHelper(effects, h.receipt.txHash, h.receipt) { h.prepareSplit(this) }
            requireNotNull(next).use {
                assertEquals(ClairveilTransactionAction.PREPARE_WITHDRAW, it.action)
                assertEquals(selected, it.proof.intent.nullifiers)
                val recorded = requireNotNull(it.helperEffects)
                assertEquals(h.scope, recorded.scope)
                assertEquals(selected, recorded.inputs)
                assertEquals(it.proof.intent.outputs.map { output -> output.commitment }, recorded.recoveryOutputs.map { output -> output.commitment })
                it.proof.intent.outputs.zip(recorded.recoveryOutputs).forEach { (output, recovery) ->
                    assertArrayEquals(output.ciphertext, recovery.ciphertext)
                    assertArrayEquals(output.viewTag, recovery.viewTag)
                    recovery.ciphertext.fill(0); recovery.viewTag.fill(0)
                    assertArrayEquals(output.ciphertext, recovery.ciphertext)
                    assertArrayEquals(output.viewTag, recovery.viewTag)
                }
            }
            assertEquals(1, h.f.requests)
            assertTrue(h.scanHeights.isEmpty())
            assertEquals(listOf(listOf(requireNotNull(h.change.nullifier)), selected, selected, selected), h.nullifierRequests.map { it.ids })
            assertEquals(listOf(h.change.commitment), h.pathRequests.single { it.height == h.receiptHeight }.ids)
            assertEquals(NoteSpendState.UNVERIFIED, h.notes.listTracked().single { it.commitment == h.primary.commitment }.state)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun aMissingCompanionUsesOneDiscoveryInsideTheSameReceiptBoundCallback(): Unit = runBlocking {
        fixture { h ->
            h.seed(includeOlderExact = false)
            val effects = h.zeroHelper()
            h.discoverCompanionDeposit(effects)
            val selected = h.f.inputs.map { requireNotNull(it.nullifier) }
            assertFalse(h.notes.listTracked().any { it.nullifier in selected })
            var callbacks = 0
            val next = h.reopen(split = true).prepareAfterHelper(effects, h.receipt.txHash, h.receipt, maxPages = 1) {
                callbacks++
                assertTrue(h.scanHeights.isEmpty()) // The helper itself was confirmed without discovery.
                h.prepareSplit(this)
            }
            requireNotNull(next).use {
                assertEquals(ClairveilTransactionAction.PREPARE_WITHDRAW, it.action)
                assertEquals(selected, it.proof.intent.nullifiers)
                assertEquals(h.root, it.proof.intent.merkleRoot)
            }
            assertEquals(1, callbacks)
            assertEquals(listOf(h.head), h.scanHeights)
            assertEquals(1, h.nullifierRequests.count { it.ids.size > selected.size })
            assertEquals(3, h.nullifierRequests.count { it.ids == selected })
            assertTrue(h.notes.listTracked().any { it.commitment == h.primary.commitment })
            assertEquals(1, h.f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun missingReceiptEvidenceResumesAtAnAdvancedCanonicalTipWithoutDiscovery(): Unit = runBlocking {
        fixture { h ->
            h.seed()
            h.head = h.receiptHeight - 1
            assertNull(h.complete())
            h.head = 20
            h.missingBlocks = setOf(h.receiptHeight - 1)
            assertNull(h.complete())
            h.missingBlocks = emptySet()
            h.changePaths = { _, paths -> paths.copy(paths = paths.paths.dropLast(1)) }
            assertNull(h.complete()) // The zero change commitment is required as well.
            h.changePaths = { _, paths -> paths }
            h.unknown = setOf(requireNotNull(h.change.nullifier))
            assertNull(h.complete())
            assertEquals(0, h.withdrawalProofRequests)
            h.unknown = emptySet()
            h.nullifierRequests.clear()
            h.blockHeights.clear()
            val next = h.reopen().prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                h.head++
                h.prepare(this)
            }
            requireNotNull(next).use {
                assertEquals(h.head, it.proof.snapshot.runtime.stateHeight)
                assertEquals(listOf(h.primary.nullifier), it.proof.intent.nullifiers)
            }
            assertTrue(h.blockHeights.containsAll(listOf(h.receiptHeight - 1, h.receiptHeight, 20L, 21L)))
            assertEquals(3, h.nullifierRequests.count { it.height == 21L && it.ids == listOf(h.primary.nullifier) })
            assertTrue(h.scanHeights.isEmpty())
            assertEquals(1, h.withdrawalProofRequests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun aStaleCachedCompanionStillNeedsASelectedUnspentCheckBeforeProving(): Unit = runBlocking {
        fixture { h ->
            h.seed(companionState = NoteSpendState.VERIFIED_UNSPENT)
            val effects = h.zeroHelper()
            val selected = h.f.inputs.map { requireNotNull(it.nullifier) }
            h.spent += selected.first()
            assertThrows(Exception::class.java) {
                runBlocking { h.reopen(split = true).prepareAfterHelper(effects, h.receipt.txHash, h.receipt) { h.prepareSplit(this) } }
            }
            assertEquals(listOf(listOf(requireNotNull(h.change.nullifier)), selected), h.nullifierRequests.map { it.ids })
            assertEquals(0, h.f.requests)
            assertEquals(0, h.broadcasts)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    @Test fun aSpentLocalCompanionCanBeReplacedOnceBeforeProvingWithoutChangingTheHelperInput(): Unit = runBlocking {
        fixture { h ->
            h.seed(companionState = NoteSpendState.UNVERIFIED)
            val stale = h.row(h.primary.note.copy(randomness = BigInteger.valueOf(988)), 8, "stale-companion")
            h.notes.upsert(listOf(stale))
            h.rejectedCompanionPaths = setOf(stale.commitment)
            val staleNullifier = requireNotNull(stale.nullifier)
            h.spent += staleNullifier
            val effects = h.zeroHelper()
            val helper = requireNotNull(h.change.nullifier)
            val selected = h.f.inputs.map { requireNotNull(it.nullifier) }

            var callbacks = 0
            val next = h.reopen(split = true).prepareAfterHelper(effects, h.receipt.txHash, h.receipt) {
                callbacks++
                h.prepareSplit(this)
            }
            requireNotNull(next).use {
                assertEquals(ClairveilTransactionAction.PREPARE_WITHDRAW, it.action)
                assertEquals(selected, it.proof.intent.nullifiers)
            }
            assertEquals(
                listOf(listOf(helper), listOf(staleNullifier, helper)) + List(3) { selected },
                h.nullifierRequests.map { it.ids }
            )
            assertEquals(1, callbacks)
            assertEquals(1, h.f.witnessCalls)
            assertEquals(1, h.f.requests)
            assertEquals(0, h.broadcasts)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    @Test fun aCompanionSpentAfterProvingNeverTriggersASecondProof(): Unit = runBlocking {
        fixture { h ->
            h.seed(companionState = NoteSpendState.UNVERIFIED)
            val alternate = h.row(h.primary.note.copy(randomness = BigInteger.valueOf(989)), 10, "unused-alternate")
            h.notes.upsert(listOf(alternate))
            h.rejectedCompanionPaths = setOf(alternate.commitment)
            val effects = h.zeroHelper()
            val helper = requireNotNull(h.change.nullifier)
            val selected = h.f.inputs.map { requireNotNull(it.nullifier) }
            h.afterSplitProof = { h.spent += selected.first() }

            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { h.reopen(split = true).prepareAfterHelper(effects, h.receipt.txHash, h.receipt) { h.prepareSplit(this) } }
            }
            assertEquals(listOf(listOf(helper)) + List(3) { selected }, h.nullifierRequests.map { it.ids })
            assertEquals(1, h.f.witnessCalls)
            assertEquals(1, h.f.requests)
            assertEquals(0, h.broadcasts)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    @Test fun aSpentRequiredHelperCannotBeReplacedByAnotherLocalNote(): Unit = runBlocking {
        fixture { h ->
            h.seed(companionState = NoteSpendState.UNVERIFIED)
            val effects = h.zeroHelper()
            val helper = requireNotNull(h.change.nullifier)
            val selected = h.f.inputs.map { requireNotNull(it.nullifier) }

            assertThrows(Exception::class.java) {
                runBlocking {
                    h.reopen(split = true).prepareAfterHelper(effects, h.receipt.txHash, h.receipt) {
                        h.spent += helper
                        h.prepareSplit(this)
                    }
                }
            }
            assertEquals(listOf(listOf(helper), selected), h.nullifierRequests.map { it.ids })
            assertEquals(0, h.f.witnessCalls)
            assertEquals(0, h.f.requests)
            assertEquals(0, h.broadcasts)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    @Test fun previousLeavesAlreadySpentParentsAndNowSpentOutputsContradictHelperEvidence(): Unit = runBlocking {
        val rejected = listOf(
            Triple("pre-existing-output", IllegalArgumentException::class.java, "Helper leaf was not appended at the receipt height"),
            Triple("previously-spent-parent", IllegalStateException::class.java, "A helper input was already spent before the receipt"),
            Triple("spent-output-at-head", IllegalStateException::class.java, "A confirmed helper output is already spent")
        )
        for ((bad, type, message) in rejected) fixture { h ->
            h.seed()
            when (bad) {
                "pre-existing-output" -> h.previousTreeSize = 1L
                "previously-spent-parent" -> h.previouslySpent = setOf(h.effects.inputs.first())
                "spent-output-at-head" -> h.spent += requireNotNull(h.primary.nullifier)
            }
            var callbacks = 0
            val error = assertThrows(bad, type) {
                runBlocking {
                    h.reopen().prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { callbacks++; h.prepare(this) }
                }
            }
            assertEquals(bad, message, error.message)
            assertEquals(bad, 0, callbacks)
            assertEquals(bad, 0, h.withdrawalProofRequests)
            assertTrue(bad, h.scanHeights.isEmpty())
        }
    }

    @Test fun aParentNotYetMarkedSpentAtReceiptLeavesTheContinuationPending(): Unit = runBlocking {
        fixture { h ->
            h.seed()
            h.receiptSpent = setOf(h.effects.inputs.first())
            assertNull(h.reopen().prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { error("Helper evidence is incomplete") })
            assertEquals(0, h.withdrawalProofRequests)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    @Test fun malformedPathsForeignOwnersAndBadEnvelopeAuthenticationNeverFallBackToDiscovery(): Unit = runBlocking {
        fixture { h ->
            h.seed(legacy = true)
            val record = h.effects
            val foreign = RootSeed.fromBytes(ByteArray(32) { 5 }).use { ClairveilCore().derivePrivacyMaterial(it) }
            foreign.use {
                val foreignScope = h.scope.copy(shieldedAddress = foreign.shieldedAddress.encoded)
                val foreignNote = h.row(h.primary.note.copy(recipient = foreign.shieldedAddress), h.receiptHeight, h.receipt.txHash)
                val wrongScope = ClairveilHelperEffects(foreignScope, h.asset, record.inputs, record.outputs, record.recoveryOutputs)
                val wrongOwner = ClairveilHelperEffects(
                    h.scope,
                    h.asset,
                    record.inputs,
                    record.outputs,
                    listOf(h.encrypt(foreignNote, 0, h.primary.commitment), record.recoveryOutputs.last())
                )
                val unauthenticated = record.recoveryOutputs.first().let { output ->
                    val modified = output.ciphertext.also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
                    ClairveilHelperOutput(output.commitment, modified, output.viewTag)
                }
                val wrongEnvelope = ClairveilHelperEffects(
                    h.scope,
                    h.asset,
                    record.inputs,
                    record.outputs,
                    listOf(unauthenticated, record.recoveryOutputs.last())
                )
                val wallet = h.reopen()
                for (invalid in listOf(wrongScope, wrongOwner, wrongEnvelope)) {
                    assertThrows(IllegalArgumentException::class.java) { runBlocking { h.complete(wallet, invalid) } }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { wallet.prepareAfterHelper(record, "another-signed-hash", h.receipt) { h.prepare(this) } }
                }
                assertTrue(h.pathRequests.isEmpty())
                h.changePaths = { _, paths ->
                    paths.copy(
                        paths = paths.paths.map { path ->
                            path.copy(siblings = listOf(Bytes32.from(ByteArray(32))) + path.siblings.drop(1))
                        }
                    )
                }
                assertThrows(IllegalArgumentException::class.java) { runBlocking { h.complete(wallet) } }
                h.changePaths = { _, paths -> paths }
                h.changeTree = { height, tree -> if (height < h.receiptHeight) tree.copy(root = Bytes32.from(ByteArray(32))) else tree }
                assertThrows(IllegalArgumentException::class.java) { runBlocking { h.complete(wallet) } }
                assertEquals(0, h.withdrawalProofRequests)
                assertTrue(h.scanHeights.isEmpty())
            }
        }
    }

    @Test fun reorgSpendAndAnotherLocalReservationAfterObservationFailBeforeTheProver(): Unit = runBlocking {
        for (race in listOf("spent", "unknown", "reserved", "receipt-reorg")) fixture { h ->
            h.seed()
            assertThrows(race, Exception::class.java) {
                runBlocking {
                    h.reopen().prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                        when (race) {
                            "spent" -> h.spent += requireNotNull(h.primary.nullifier)
                            "unknown" -> h.unknown += requireNotNull(h.primary.nullifier)
                            "reserved" -> h.storage.manager(h.scope).prepareSpendableReservation(listOf(h.f.inputs.first()), ClairveilNoteReservationManager.KIND_WITHDRAW)
                            "receipt-reorg" -> h.receiptFork++
                        }
                        h.prepare(this)
                    }
                }
            }
            assertEquals(race, 0, h.withdrawalProofRequests)
            assertEquals(0, h.broadcasts)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    @Test fun unsupportedBlockIdentitiesUseTheAuthenticatedEffectsThroughTheLegacyReader(): Unit = runBlocking {
        fixture { h ->
            h.seed(legacy = true)
            h.blockHashes = false
            requireNotNull(h.complete()).use { assertEquals(listOf(h.primary.nullifier), it.proof.intent.nullifiers) }
            assertEquals(listOf(h.head), h.scanHeights)
            assertEquals(1, h.withdrawalProofRequests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun selectedNoteSpentDuringApprovalPreventsBroadcastWithoutScanning(): Unit = runBlocking {
        fixture { h ->
            h.seed()
            val next = requireNotNull(h.complete())
            h.beforeSend = { h.spent += requireNotNull(h.primary.nullifier) }
            assertThrows(Exception::class.java) { runBlocking { next.submit() } }
            assertEquals(1, h.withdrawalProofRequests)
            assertEquals(0, h.broadcasts)
            assertTrue(h.scanHeights.isEmpty())
        }
    }

    private suspend fun fixture(block: suspend (PointHelperWithdrawalFixture) -> Unit) {
        RealWalletFixture.create(AuditKind.TRANSFER).use { f -> PointHelperWithdrawalFixture(f).use { block(it) } }
    }
}
