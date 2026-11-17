package io.clairveil.core.scan

import io.clairveil.core.types.Bytes32

public data class NoteScanResult(
    public val recoveredNotes: List<RecoveredNote>,
    public val spentNullifiers: List<Bytes32>,
    public val latestHeightOrBlock: Long
)
