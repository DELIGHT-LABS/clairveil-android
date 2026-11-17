package io.clairveil.core.runtime

import java.math.BigInteger

public data class AuditKeyScheduleV2(
    public val activeEpoch: BigInteger,
    public val nextActivationHeight: Long,
    public val nextEpoch: BigInteger,
    public val halted: Boolean,
    public val stateHeight: Long
) {
    init {
        require(activeEpoch.signum() > 0 && activeEpoch.bitLength() <= 64)
        require(nextEpoch.signum() >= 0 && nextEpoch.bitLength() <= 64)
        require(stateHeight >= 0 && nextActivationHeight >= 0)
        require((nextEpoch.signum() == 0) == (nextActivationHeight == 0L))
        require(nextEpoch.signum() == 0 || nextEpoch > activeEpoch && nextActivationHeight > stateHeight)
    }
}
