package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.support.RealWalletFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProjectedWithdrawalTest {
    @Test fun legacyJournalStillUsesOneScanButEliminatesDuplicateDiscoveryAndFullBatches(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            val all = h.notes.listTracked().map { requireNotNull(it.nullifier).toHex() }.toSet()
            val chosen = setOf(requireNotNull(h.primary.nullifier).toHex())
            for (legacy in listOf(true, false)) {
                h.r.calls.clear()
                val start = System.nanoTime()
                var observed = 0L
                var scansAtProjection = 0
                var fullAtProjection = 0
                fun observe() {
                    observed = System.nanoTime()
                    h.requests().let { (scans, batches) -> scansAtProjection = scans; fullAtProjection = batches.count { it == all } }
                }
                val result = if (legacy) {
                    // Model the historical call graph: host scan, SDK projection scan, and ordinary inventory.
                    // The current continuation deliberately rejects a callback using the unscoped wallet.
                    repeat(2) { h.wallet.refreshBalance(h.asset) }
                    observe()
                    h.prepare(h.wallet)
                } else {
                    h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                        observe()
                        h.prepare(this)
                    }
                }
                val ready = System.nanoTime()
                val step = requireNotNull(result)
                assertEquals(ClairveilTransactionAction.WITHDRAW, step.action)
                assertEquals(listOf(h.primary.nullifier), step.proof.intent.nullifiers)
                val (scans, batches) = h.requests()
                assertEquals(if (legacy) 2 else 1, scans)
                assertEquals(if (legacy) 3 else 1, batches.count { it == all })
                assertEquals(0, scans - scansAtProjection)
                assertEquals(if (legacy) 1 else 0, batches.count { it == all } - fullAtProjection)
                assertEquals(3, batches.count { it == chosen }) // Reservation, pre-disclosure and post-verification.
                assertEquals(batches.size, batches.count { it == all || it == chosen })
                println("legacy-helper old_host_call_graph=$legacy scans=$scans full=${batches.count { it == all }} selected=${batches.count { it == chosen }} receipt_to_projection_ms=${(observed - start) / 1_000_000} projection_to_proof_ms=${(ready - observed) / 1_000_000}")
                step.discard()
            }
            assertEquals(2, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun callbackCannotReturnAnOuterWalletProofEvenWithTheExactSameHelperInput(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            lateinit var returned: ClairveilPreparedTransaction
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                        h.prepare(h.wallet).also { returned = it }
                    }
                }
            }
            assertEquals(listOf(h.primary.nullifier), returned.proof.intent.nullifiers)
            assertThrows(IllegalStateException::class.java) { runBlocking { returned.submit() } }
            requireNotNull(h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { h.prepare(this) }).discard()
            assertEquals(2, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun returningAnotherSessionsProofDiscardsBothItAndTheAbandonedScopedProof(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            val other = HelperWithdrawalFixture(f)
            h.seed()
            other.seed()
            lateinit var abandoned: ClairveilPreparedTransaction
            lateinit var substituted: ClairveilPreparedTransaction
            other.storage.use {
                assertThrows(IllegalStateException::class.java) {
                    runBlocking {
                        h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                            abandoned = h.prepare(this)
                            other.prepare(other.wallet).also { substituted = it }
                        }
                    }
                }
                assertEquals(abandoned.proof.intent.nullifiers, substituted.proof.intent.nullifiers)
                assertThrows(IllegalStateException::class.java) { runBlocking { abandoned.submit() } }
                assertThrows(IllegalStateException::class.java) { runBlocking { substituted.submit() } }
                requireNotNull(h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { h.prepare(this) }).discard()
                other.prepare(other.wallet).discard()
                assertEquals(4, f.requests)
                assertEquals(0, h.broadcasts + other.broadcasts)
            }
        }
    }

    @Test fun scopedProofCannotBeApprovedUntilTheCallbackReturnsAndCancellationDiscardsIt(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            val held = CompletableDeferred<ClairveilPreparedTransaction>()
            val continuation = launch {
                h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                    val step = prepareWithdrawStep(h.asset, h.amount, h.recipient, h.expiry, relayed = true)
                    org.junit.Assert.assertTrue(step.canRelay)
                    assertThrows(IllegalStateException::class.java) { runBlocking { step.submit() } }
                    assertThrows(IllegalStateException::class.java) { runBlocking { step.handoff() } }
                    assertThrows(IllegalStateException::class.java) { runBlocking { step.use { throw AssertionError("Approval was opened inside the callback") } } }
                    held.complete(step)
                    awaitCancellation()
                }
            }
            val abandoned = held.await()
            continuation.cancelAndJoin()
            assertThrows(IllegalStateException::class.java) { runBlocking { abandoned.handoff() } }
            val ready = requireNotNull(h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { h.prepare(this) })
            ready.use { assertEquals(listOf(h.primary.nullifier), it.proof.intent.nullifiers) }
            assertEquals(2, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun delayedVisibilityAndReadFailureResumeTheOriginalReceiptOnANewWalletWithoutResubmitting(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed(outputs = false)
            suspend fun resume(wallet: ClairveilWallet) = wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { h.prepare(this) }
            assertNull(resume(h.wallet))
            h.notes.upsert(listOf(h.primary))
            assertNull(resume(h.wallet)) // Change is required even though its value is zero.
            h.notes.upsert(listOf(h.change))
            h.r.failNullifiers = IllegalStateException("temporarily offline")
            assertNull(resume(h.wallet))
            assertEquals(0, f.requests)
            h.r.failNullifiers = null
            val reopened = h.reopen()
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { reopened.prepareAfterHelper(h.effects, "different", h.receipt) { h.prepare(this) } }
            }
            requireNotNull(resume(reopened)).use { assertEquals(ClairveilTransactionAction.WITHDRAW, it.action) }
            assertEquals(1, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun anOlderExactAmountCannotReplaceTheReceiptOutputAndAnEscapedReceiverCannotReuseIt(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            h.notes.upsert(listOf(h.row(h.primary.note.copy(randomness = java.math.BigInteger.valueOf(640)), 2)))
            var escaped: ClairveilWallet? = null
            val next = h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                escaped = this
                h.prepare(this).also {
                    assertThrows(IllegalStateException::class.java) { runBlocking { h.prepare(this@prepareAfterHelper) } }
                }
            }
            requireNotNull(next).use { assertEquals(listOf(h.primary.nullifier), it.proof.intent.nullifiers) }
            assertThrows(IllegalStateException::class.java) { runBlocking { h.prepare(requireNotNull(escaped)) } }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                        prepareWithdrawStep(AssetId("other"), h.amount, h.recipient, h.expiry)
                    }
                }
            }
            assertEquals(1, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun consumptionReservationAndReorgAfterObservationCannotReachTheProver(): Unit = runBlocking {
        for (race in listOf("spent", "unknown", "reserved", "reorg", "pruned-root", "logout")) RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            assertThrows(Exception::class.java) {
                runBlocking {
                    h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) {
                        when (race) {
                            "spent" -> h.r.spent += requireNotNull(h.primary.nullifier).toHex()
                            "unknown" -> h.r.failNullifiers = IllegalStateException("offline")
                            "reserved" -> h.storage.manager(h.scope).prepareSpendableReservation(f.inputs, ClairveilNoteReservationManager.KIND_WITHDRAW)
                            "reorg" -> h.fork++
                            "pruned-root" -> f.pathSnapshotHeight = -1
                            "logout" -> f.material.close()
                        }
                        h.prepare(this)
                    }
                }
            }
            assertEquals(race, 0, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun aCompetingSpendWhileTheSignerIsOpenStillStopsBeforeBroadcast(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            val next = requireNotNull(h.wallet.prepareAfterHelper(h.effects, h.receipt.txHash, h.receipt) { h.prepare(this) })
            assertNotNull(next.proof)
            assertEquals(0, h.broadcasts)
            h.beforeSend = { h.r.spent += requireNotNull(h.primary.nullifier).toHex() }
            assertThrows(Exception::class.java) { runBlocking { next.submit() } }
            assertEquals(1, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }
}
