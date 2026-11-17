package io.clairveil.core.crypto

import java.math.BigInteger

internal data class EdwardsPoint(
    val x: BigInteger,
    val y: BigInteger
)
