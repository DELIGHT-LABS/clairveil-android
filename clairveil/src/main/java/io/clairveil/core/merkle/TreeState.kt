package io.clairveil.core.merkle

import io.clairveil.core.types.Bytes32

public data class TreeState(
    public val root: Bytes32,
    public val height: Long,
    public val size: Long,
    public val depth: Int = 0,
    public val initialized: Boolean = size > 0,
    public val maxLeaves: Long = 0,
    public val remainingLeaves: Long = 0
) {
    public val leafCount: Long
        get() = size
}
