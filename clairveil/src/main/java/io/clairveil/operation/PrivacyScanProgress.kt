package io.clairveil.operation

import io.clairveil.core.scan.NoteScanResult

public data class PrivacyScanProgress(
    public val delta: NoteScanResult,
    public val events: Int,
    public val pages: Int,
    public val nextHeight: Long?,
    public val hasMore: Boolean
)
