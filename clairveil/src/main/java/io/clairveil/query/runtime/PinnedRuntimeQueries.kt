package io.clairveil.query.runtime

import io.clairveil.core.query.CircuitConfig
import io.clairveil.core.query.DisclosureConfig
import io.clairveil.core.query.PrivacyBlockSource

/** Optional transport capability; all three reads must use the same operator as the privacy queries. */
public interface PinnedRuntimeQueries : PrivacyBlockSource {
    public suspend fun circuitConfigAt(height: Long): CircuitConfig
    public suspend fun disclosureConfigAt(height: Long): DisclosureConfig
}
