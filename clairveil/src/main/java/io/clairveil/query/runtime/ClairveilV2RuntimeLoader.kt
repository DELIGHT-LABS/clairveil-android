package io.clairveil.query.runtime

import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeSource
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.query.ClairveilPrivacyReadApi

/** Uses an operator-trusted query source. Matching pins and PoP do not replace a light-client inclusion proof. */
public class ClairveilV2RuntimeLoader(private val api: ClairveilPrivacyReadApi, private val trust: V2RuntimeTrust) : V2RuntimeSource {
    override suspend fun load(): V2RuntimeSnapshot {
        val observed = api.getObservedChainId()
        require(observed == trust.chainId) { "Query source belongs to another chain" }
        val config = api.getAuditConfigurationV2()
        require(config.stateHeight > 0) { "A committed runtime snapshot is required" }
        val schedule = api.getAuditKeyScheduleV2(config.stateHeight)
        val key = api.getAuditKeyV2(schedule.activeEpoch, config.stateHeight)
        return V2RuntimeSnapshot.verify(trust, observed, config, schedule, key, api.getCircuitConfig(), api.getDisclosureConfig())
    }
}
