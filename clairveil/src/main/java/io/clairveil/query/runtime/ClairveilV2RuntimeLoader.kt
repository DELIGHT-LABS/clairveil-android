package io.clairveil.query.runtime

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeSource
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.query.ClairveilPrivacyReadApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Uses an operator-trusted query source. Height-pinned reads may run concurrently.
 * Matching pins and PoP do not replace a light-client inclusion proof.
 */
public class ClairveilV2RuntimeLoader(private val api: ClairveilPrivacyReadApi, private val trust: V2RuntimeTrust) : V2RuntimeSource {
    private val gate = Mutex()
    private var cached: V2RuntimeSnapshot? = null
    private var highWater = 0L

    override suspend fun load(): V2RuntimeSnapshot = gate.withLock {
        val pinned = api as? PinnedRuntimeQueries
        val block = pinned?.blockId()
        // A missing endpoint may be temporary. Reprobe next time, but never downgrade an established anchor.
        if (block == null && cached != null) {
            throw ClairveilException(ClairveilErrorCode.QUERY_UNAVAILABLE, "Runtime head identity is unavailable")
        }
        if (block != null) {
            require(block.chainId == trust.chainId && block.height >= highWater) { "Runtime head is on another chain or behind the last observation" }
            val previous = cached?.block
            if (previous != null && previous.height == block.height && previous != block) {
                throw ClairveilException(ClairveilErrorCode.INVALID_CURSOR, "Conflicting committed blocks; reconcile the checkpoint")
            }
            cached?.takeIf { it.block == block }?.let { return@withLock it }
        }
        val state = if (block == null) loadUncached() else loadPinned(pinned, block)
        require(state.stateHeight >= highWater) { "Runtime source regressed" }
        highWater = state.stateHeight
        cached = state.takeIf { block != null }
        state
    }

    private suspend fun loadPinned(pinned: PinnedRuntimeQueries, block: PrivacyBlockId): V2RuntimeSnapshot = coroutineScope {
        val height = block.height
        val config = async { api.getAuditConfigurationV2(height).also { require(it.stateHeight == height) } }
        val activeKey = async {
            val schedule = api.getAuditKeyScheduleV2(height)
            require(schedule.stateHeight == height) { "Audit key schedule does not match the pinned height" }
            schedule to api.getAuditKeyV2(schedule.activeEpoch, height)
        }
        val circuits = async { pinned.circuitConfigAt(height) }
        val disclosure = async { pinned.disclosureConfigAt(height) }
        val (schedule, key) = activeKey.await()
        val snapshot = V2RuntimeSnapshot.verify(trust, block.chainId, config.await(), schedule, key, circuits.await(), disclosure.await())
        val confirmed = pinned.blockId(height)
            ?: throw ClairveilException(ClairveilErrorCode.QUERY_UNAVAILABLE, "Pinned runtime block identity is unavailable")
        if (confirmed != block) throw ClairveilException(ClairveilErrorCode.INVALID_CURSOR, "Block changed during runtime verification")
        snapshot.atBlock(block)
    }

    private suspend fun loadUncached(): V2RuntimeSnapshot {
        val observed = api.getObservedChainId()
        require(observed == trust.chainId) { "Query source belongs to another chain" }
        val config = api.getAuditConfigurationV2()
        require(config.stateHeight > 0) { "A committed runtime snapshot is required" }
        val schedule = api.getAuditKeyScheduleV2(config.stateHeight)
        val key = api.getAuditKeyV2(schedule.activeEpoch, config.stateHeight)
        // A legacy provider may support historical audit state but only expose the V1 config cross-checks at latest.
        return V2RuntimeSnapshot.verify(trust, observed, config, schedule, key, api.getCircuitConfig(), api.getDisclosureConfig())
    }
}
