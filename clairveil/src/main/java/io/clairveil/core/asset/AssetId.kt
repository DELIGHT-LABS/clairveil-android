package io.clairveil.core.asset

import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32

public data class AssetId(public val value: String) {
    /** Hashes value as a denom, not as an opaque `field:` placeholder returned by unresolved scans. */
    public fun toFieldBytes(): Bytes32 = Bytes32.from(GoClairveilCompat.canonicalBytes(GoClairveilCompat.assetIdField(value)))

    init {
        clairveilRequire(value.isNotBlank(), ClairveilErrorCode.INVALID_AMOUNT) {
            "Asset id must not be blank"
        }
        clairveilRequire(value.length <= 128, ClairveilErrorCode.INVALID_AMOUNT) {
            "Asset id is too long"
        }
    }
}
