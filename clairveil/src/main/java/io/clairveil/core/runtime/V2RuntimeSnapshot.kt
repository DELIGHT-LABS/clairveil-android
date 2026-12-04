package io.clairveil.core.runtime

import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.query.CircuitConfig
import io.clairveil.core.query.DisclosureConfig
import io.clairveil.core.types.Bytes32

/** Validated configuration snapshot, not a proof of node honesty or SDK transaction/prover readiness. */
public class V2RuntimeSnapshot private constructor(
    public val trust: V2RuntimeTrust,
    public val stateHeight: Long,
    public val auditKey: AuditEpochKeyV2,
    public val schedule: AuditKeyScheduleV2,
    /** Node-local diagnostic sampled at full verification; not a live readiness signal or a gate for pinned keys. */
    public val manifestAvailable: Boolean
) {
    public var block: PrivacyBlockId? = null
        private set
    internal fun atBlock(id: PrivacyBlockId): V2RuntimeSnapshot {
        require(block == null && id.chainId == trust.chainId && id.height == stateHeight)
        return also { block = id }
    }

    public val networkDigest: Bytes32 = AuditContextV2.networkDigest(trust.chainId, trust.networkNonce)
    public companion object {
        public fun verify(
            trust: V2RuntimeTrust,
            observedChainId: String?,
            configuration: AuditConfigurationV2,
            schedule: AuditKeyScheduleV2,
            response: AuditKeyQueryV2,
            circuits: CircuitConfig,
            disclosure: DisclosureConfig
        ): V2RuntimeSnapshot {
            require(observedChainId == trust.chainId) { "Observed chain ID does not match trusted network" }
            require(configuration.networkNonce == trust.networkNonce && configuration.initialHeight == trust.initialHeight) { "Genesis identity mismatch" }
            require(configuration.circuitIdentity.contentEquals(AuditCircuitIdentity.encode(trust.circuitIdentity))) { "Consensus circuit identity mismatch" }
            require(schedule.stateHeight == configuration.stateHeight && response.stateHeight == configuration.stateHeight) { "Runtime queries are from different heights" }
            require(circuits.activeSetId == AuditContextV2.CIRCUIT_SET_ID && circuits.curve == "BN254" && circuits.schemaVersion == "v1")
            require(circuits.circuitSetIdentity == trust.circuitIdentity) { "Circuit configuration disagrees with trusted identity" }
            require(disclosure.payloadVersion == "privacy-fixed-v2" && disclosure.auditDisclosureRequired) { "Unsupported disclosure contract" }
            val network = AuditContextV2.networkDigest(trust.chainId, trust.networkNonce)
            val key = AuditEpochKeyV2.parse(response.record, network, trust.initialHeight)
            require(key.epoch == schedule.activeEpoch && key.activationHeight <= configuration.stateHeight && key.registeredHeight <= configuration.stateHeight) { "Audit key is not active at snapshot height" }
            val epoch = ByteArray(8).also { schedule.activeEpoch.toByteArray().takeLast(8).toByteArray().let { raw -> raw.copyInto(it, 8 - raw.size) } }
            require(response.storeKey.contentEquals(byteArrayOf(0x16) + epoch)) { "Audit key store identity mismatch" }
            return V2RuntimeSnapshot(trust, configuration.stateHeight, key, schedule, circuits.manifestAvailable)
        }
    }
}
