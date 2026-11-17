package io.clairveil.core.account

import io.clairveil.core.types.Bytes32
import java.math.BigInteger

public data class ShieldedPublicKey(
    public val x: BigInteger,
    public val y: BigInteger,
    public val compressed: Bytes32
)
