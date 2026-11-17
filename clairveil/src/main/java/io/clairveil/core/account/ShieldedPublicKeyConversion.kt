package io.clairveil.core.account

import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.types.Bytes32

internal fun EdwardsPoint.toPublicKey(compressed: ByteArray): ShieldedPublicKey =
    ShieldedPublicKey(
        x = x,
        y = y,
        compressed = Bytes32.from(compressed)
    )
