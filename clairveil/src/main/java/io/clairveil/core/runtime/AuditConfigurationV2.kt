package io.clairveil.core.runtime

import io.clairveil.core.types.Bytes32

public class AuditConfigurationV2(public val networkNonce: Bytes32, public val initialHeight: Long, circuitIdentity: ByteArray, public val stateHeight: Long) {
    private val identity = circuitIdentity.copyOf()
    public val circuitIdentity: ByteArray get() = identity.copyOf()
    init {
        require(initialHeight > 0 && stateHeight >= initialHeight - 1)
        require(identity.isNotEmpty() && identity.size <= 8192)
    }
}
