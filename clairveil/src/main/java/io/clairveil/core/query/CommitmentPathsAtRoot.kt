package io.clairveil.core.query

import io.clairveil.core.types.Bytes32

public data class CommitmentPathsAtRoot(
    public val root: Bytes32,
    public val snapshotHeight: Long,
    public val leafCount: Long,
    public val paths: List<CommitmentPathAtRoot>
)
