package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.protocol.ClairveilProtocol

public data class PrivacyScanPageV2(
    public val summaries: List<PrivacyScanSummaryV2>,
    public val outputs: List<PrivacyScanOutputV2>,
    public val nextCursor: PrivacyScanCursorV1,
    public val hasMore: Boolean,
    public val outputLimit: Int = 0,
    public val eventLimit: Int = 0,
    public val maxEncodedBytes: Long = 0,
    public val scannedEventCount: Int = 0,
    public val encodedBytes: Long = 0,
    public val scanSchemaVersion: String = ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION
) {
    init {
        clairveilRequire(scanSchemaVersion == ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan schema version $scanSchemaVersion"
        }
        clairveilRequire(outputLimit >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output limit must be non-negative"
        }
        clairveilRequire(eventLimit >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan event limit must be non-negative"
        }
        clairveilRequire(scannedEventCount >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan scanned event count must be non-negative"
        }
        clairveilRequire(maxEncodedBytes >= 0 && encodedBytes >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan byte counters must be non-negative"
        }
    }
}
