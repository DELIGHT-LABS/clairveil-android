package io.clairveil.core.note

import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.GoClairveilCompat

public fun ClairveilNote.matchesAssetId(assetId: AssetId): Boolean =
    this.assetId == assetId || assetField == GoClairveilCompat.assetIdField(assetId.value)

public fun ClairveilNote.withResolvedAssetId(assetId: AssetId): ClairveilNote =
    if (matchesAssetId(assetId) && this.assetId != assetId) {
        withMetadata(asset = assetId)
    } else {
        this
    }
