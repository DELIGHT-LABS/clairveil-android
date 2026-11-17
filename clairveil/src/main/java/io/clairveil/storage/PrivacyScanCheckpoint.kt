package io.clairveil.storage

import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanValidationStateSnapshotV2

public data class PrivacyScanCheckpoint(
    public val cursor: PrivacyScanCursorV1?,
    public val validation: PrivacyScanValidationStateSnapshotV2?
)
