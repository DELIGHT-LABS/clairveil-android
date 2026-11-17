package io.clairveil.core.scan

import io.clairveil.core.note.ClairveilNoteFormat

public class ValidatedPrivacyScanPageV2 internal constructor(
    page: PrivacyScanPageV2,
    public val format: ClairveilNoteFormat = ClairveilNoteFormat.AUDIT_V2
) {
    private val validated = page
    public val page: PrivacyScanPageV2 get() = if (format == ClairveilNoteFormat.AUDIT_V2) validated.detached() else validated
    public val summaries: List<PrivacyScanSummaryV2> get() = page.summaries
    public val outputs: List<ValidatedPrivacyScanOutputV2> get() = page.outputs.map(::ValidatedPrivacyScanOutputV2)
    public val rawOutputs: List<PrivacyScanOutputV2> get() = page.outputs
    public val nextCursor: PrivacyScanCursorV1 = page.nextCursor
    public val hasMore: Boolean = page.hasMore
    public val scanSchemaVersion: String = page.scanSchemaVersion
}
