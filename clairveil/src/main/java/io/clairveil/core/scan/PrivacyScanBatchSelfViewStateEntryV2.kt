package io.clairveil.core.scan

public data class PrivacyScanBatchSelfViewStateEntryV2(
    public val eventKey: String,
    public val selfViewEnabled: Boolean
) {
    init {
        requirePrivacyScanValidationEventKey(eventKey)
    }
}
