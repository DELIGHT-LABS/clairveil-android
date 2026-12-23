package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditFieldCircuit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One shared worker for the native engine. Only foreground work may wait for its permit. */
internal class AuditProverWorker {
    data class CircuitKey(val circuit: AuditFieldCircuit, val r1cs: String, val provingKey: String, val rawKey: String? = null)

    private val permit = Semaphore(1)
    private val gate = Any()
    private var foregroundCount = 0
    private var warming: WarmUp? = null

    private class WarmUp(val key: CircuitKey) {
        val completed = CompletableDeferred<Boolean>()
        var superseded = false // Protected by gate. An already-started JNI call can't be interrupted.
    }

    suspend fun <T> foreground(key: CircuitKey?, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        synchronized(gate) {
            foregroundCount++
            warming?.let { if (it.key != key) it.superseded = true }
        }
        try {
            return block()
        } finally {
            synchronized(gate) { foregroundCount-- }
        }
    }

    suspend fun <T> run(block: suspend () -> T): T = permit.withPermit {
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            block().also { currentCoroutineContext().ensureActive() }
        }
    }

    suspend fun <T : Any> warmUp(key: CircuitKey, prepare: suspend () -> T?, load: suspend (T) -> Boolean): Boolean {
        currentCoroutineContext().ensureActive()
        val existing: WarmUp?
        val attempt: WarmUp
        synchronized(gate) {
            if (foregroundCount != 0) return false
            existing = warming
            if (existing != null) {
                if (existing.key != key || existing.superseded) return false
                attempt = existing
            } else {
                if (!permit.tryAcquire()) return false
                attempt = WarmUp(key)
                warming = attempt
            }
        }
        if (existing != null) return existing.completed.await()

        var loaded = false
        try {
            withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                if (!isCurrent(attempt)) return@withContext
                val prepared = prepare() ?: return@withContext
                currentCoroutineContext().ensureActive()
                if (isCurrent(attempt)) loaded = load(prepared)
            }
            currentCoroutineContext().ensureActive()
            return loaded
        } finally {
            synchronized(gate) { warming = null }
            permit.release()
            // A cancelled leader must release its joiners too. If native code already finished,
            // its public cache entry is still usable; the cancelled caller never receives success.
            attempt.completed.complete(loaded)
        }
    }

    private fun isCurrent(attempt: WarmUp): Boolean = synchronized(gate) { !attempt.superseded }
}
