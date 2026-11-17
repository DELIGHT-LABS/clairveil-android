package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire

public data class PrivacyScanValidationStateSnapshotV2(
    public val version: String = PrivacyScanValidationStateV2.VERSION,
    public val batchSelfViewByEvent: List<PrivacyScanBatchSelfViewStateEntryV2> = emptyList(),
    public val pendingSummaries: List<PrivacyScanSummaryV2> = emptyList(),
    public val pendingOutputs: List<PrivacyScanOutputV2> = emptyList()
) {
    init {
        clairveilRequire(version == PrivacyScanValidationStateV2.VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan validation state version $version"
        }
        clairveilRequire(
            batchSelfViewByEvent.map { it.eventKey }.distinct().size == batchSelfViewByEvent.size,
            ClairveilErrorCode.INVALID_CURSOR
        ) {
            "Privacy scan validation state contains duplicate event keys"
        }
    }
}
