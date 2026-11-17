package io.clairveil.sample.data

import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanValidationStateSnapshotV2

internal data class SampleCheckpoint(val cursor: PrivacyScanCursorV1?, val validation: PrivacyScanValidationStateSnapshotV2?)
