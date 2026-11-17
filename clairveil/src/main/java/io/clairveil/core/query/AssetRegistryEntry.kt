package io.clairveil.core.query

import io.clairveil.core.types.Bytes32

public data class AssetRegistryEntry(
    public val canonicalDenom: String,
    public val assetId: Bytes32
)
