package io.clairveil.core.scan

/** An event whose complete ordered output set has passed the selected scan contract. */
public class CompletedPrivacyScanEvent internal constructor(
    public val summary: PrivacyScanSummaryV2,
    public val outputs: List<PrivacyScanOutputV2>
)
