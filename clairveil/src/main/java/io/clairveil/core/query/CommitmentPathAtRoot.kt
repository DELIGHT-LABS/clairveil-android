package io.clairveil.core.query

import io.clairveil.core.types.Bytes32

public data class CommitmentPathAtRoot(
    public val commitment: Bytes32,
    public val leafIndex: Long,
    public val siblings: List<Bytes32>,
    public val pathHelper: List<Int>
)
