package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditFieldCircuit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditProverWorkerTest {
    private val deposit = AuditProverWorker.CircuitKey(AuditFieldCircuit.DEPOSIT, "deposit-r1cs", "deposit-pk")
    private val withdraw = AuditProverWorker.CircuitKey(AuditFieldCircuit.WITHDRAW, "withdraw-r1cs", "withdraw-pk")

    @Test
    fun samePinSharesPendingWarmUpAndDifferentPinsDoNotQueue(): Unit = runBlocking {
        withTimeout(5_000) {
            val worker = AuditProverWorker()
            val preparing = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val leader = async {
                worker.warmUp(deposit, prepare = { preparing.complete(Unit); finish.await() }, load = { true })
            }
            preparing.await()
            val same = async(start = CoroutineStart.UNDISPATCHED) { worker.noAdditionalDecode(deposit) }
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { worker.noAdditionalDecode(deposit) }
            cancelled.cancelAndJoin()
            assertFalse(leader.isCompleted)
            assertFalse(worker.noAdditionalDecode(deposit.copy(provingKey = "different-pk")))
            assertFalse(worker.noAdditionalDecode(withdraw))
            finish.complete(Unit)
            assertTrue(leader.await())
            assertTrue(same.await())
        }
    }

    @Test
    fun activeSameCircuitProofWaitsForItsExistingWarmUp(): Unit = runBlocking {
        withTimeout(5_000) {
            val worker = AuditProverWorker()
            val preparing = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            var cached = false
            val warming = async {
                worker.warmUp(deposit, prepare = { preparing.complete(Unit); finish.await() }, load = { cached = true; true })
            }
            preparing.await()
            val proving = async(start = CoroutineStart.UNDISPATCHED) { worker.foreground(deposit) { worker.run { cached } } }
            assertFalse(proving.isCompleted)
            finish.complete(Unit)
            assertTrue(warming.await())
            assertTrue(proving.await())
        }
    }

    @Test
    fun activeUnrelatedProofSkipsNewHintsAndSupersedesAQueuedDecode(): Unit = runBlocking {
        withTimeout(5_000) {
            val worker = AuditProverWorker()
            val preparing = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val hint = async {
                worker.warmUp(deposit, prepare = { preparing.complete(Unit); finish.await() }, load = { error("Superseded decode") })
            }
            preparing.await()
            // No worker permit is held by this foreground attempt (as during snapshot/witness work).
            worker.foreground(withdraw) {
                assertFalse(worker.noAdditionalDecode(withdraw))
                finish.complete(Unit)
                assertFalse(hint.await())
                assertFalse(worker.noAdditionalDecode(deposit))
            }
            assertTrue(worker.warmUp(deposit, prepare = { Unit }, load = { true }))
        }
    }

    @Test
    fun cancelledLeaderReleasesItsWaiterAndTheWorker(): Unit = runBlocking {
        withTimeout(5_000) {
            val worker = AuditProverWorker()
            val preparing = CompletableDeferred<Unit>()
            val neverReady = CompletableDeferred<Unit>()
            val leader = async {
                worker.warmUp(deposit, prepare = { preparing.complete(Unit); neverReady.await() }, load = { error("Cancelled decode") })
            }
            preparing.await()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { worker.noAdditionalDecode(deposit) }
            leader.cancelAndJoin()
            assertFalse(waiter.await())
            assertTrue(worker.warmUp(deposit, prepare = { Unit }, load = { true }))
        }
    }

    @Test
    fun cacheTrimWaitsForAnActiveLoadAndDropsNewWarmUpHints(): Unit = runBlocking {
        withTimeout(5_000) {
            val worker = AuditProverWorker()
            val decoding = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            var cached = false
            val hint = async {
                worker.warmUp(deposit, prepare = { Unit }, load = {
                    decoding.complete(Unit)
                    finish.await()
                    cached = true
                    true
                })
            }
            decoding.await()
            val trim = async(start = CoroutineStart.UNDISPATCHED) {
                worker.foreground(null) { worker.run { assertTrue(cached); cached = false } }
            }
            assertFalse(trim.isCompleted)
            assertFalse(worker.noAdditionalDecode(deposit))
            finish.complete(Unit)
            assertTrue(hint.await())
            trim.await()
            assertFalse(cached)
        }
    }

    private suspend fun AuditProverWorker.noAdditionalDecode(key: AuditProverWorker.CircuitKey): Boolean =
        warmUp<Unit>(key, prepare = { error("Additional file lookup") }, load = { error("Additional decode") })
}
