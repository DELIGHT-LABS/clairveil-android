package io.clairveil.core.note

import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.types.Bytes32

public data class SpendableNote(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val merklePath: MerklePath,
    public val nullifier: Bytes32? = null
)
