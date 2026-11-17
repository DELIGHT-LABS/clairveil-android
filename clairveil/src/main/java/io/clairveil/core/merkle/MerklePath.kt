package io.clairveil.core.merkle

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32

public data class MerklePath(
    public val root: Bytes32,
    public val siblings: List<Bytes32>,
    public val leafIndex: Long,
    public val pathHelper: List<Int> = emptyList()
) {
    init {
        clairveilRequire(leafIndex >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Merkle leaf index must be non-negative"
        }
    }
}
