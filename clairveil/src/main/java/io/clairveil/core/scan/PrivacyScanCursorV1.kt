package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire

public data class PrivacyScanCursorV1(
    public val chainId: String,
    public val height: Long = 0,
    public val globalSequence: Long = 0,
    public val outputIndex: Int = 0,
    public val outputLimit: Int? = null,
    public val eventLimit: Int? = null,
    public val maxEncodedBytes: Long? = null,
    public val eventTypes: List<String> = emptyList()
) {
    init {
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor chain id must not be blank"
        }
        clairveilRequire(height >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor height must be non-negative"
        }
        clairveilRequire(globalSequence >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor global sequence must be non-negative"
        }
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor output index must be non-negative"
        }
        clairveilRequire(outputLimit == null || outputLimit > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan output limit must be positive"
        }
        clairveilRequire(eventLimit == null || eventLimit > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan event limit must be positive"
        }
        clairveilRequire(maxEncodedBytes == null || maxEncodedBytes > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan byte limit must be positive"
        }
        clairveilRequire(eventTypes.none { it.isBlank() }, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan event types must not contain blank values"
        }
    }

    public fun advancesFrom(previous: PrivacyScanCursorV1): Boolean =
        height > previous.height ||
            (height == previous.height && globalSequence > previous.globalSequence) ||
            (height == previous.height && globalSequence == previous.globalSequence && outputIndex > previous.outputIndex)

    internal fun compareTo(other: PrivacyScanCursorV1): Int =
        when {
            height != other.height -> height.compareTo(other.height)
            globalSequence != other.globalSequence -> globalSequence.compareTo(other.globalSequence)
            else -> outputIndex.compareTo(other.outputIndex)
        }
}
