package io.clairveil.core.runtime

import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.types.Bytes32

/** Pins from authenticated network configuration. Never bootstrap these from the same untrusted response. */
public class V2RuntimeTrust(
    public val chainId: String,
    public val networkNonce: Bytes32,
    public val initialHeight: Long,
    circuitIdentity: CircuitSetIdentity
) {
    private val identity = circuitIdentity.copy(circuits = circuitIdentity.circuits.toList())
    public val circuitIdentity: CircuitSetIdentity get() = identity.copy(circuits = identity.circuits.toList())
    init {
        require(chainId.isNotEmpty() && chainId.all { it.code in 0x20..0x7e } && initialHeight > 0)
        AuditCircuitIdentity.validate(identity)
    }
}
