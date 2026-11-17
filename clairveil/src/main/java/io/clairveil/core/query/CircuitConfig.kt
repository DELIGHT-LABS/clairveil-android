package io.clairveil.core.query

public data class CircuitConfig(
    public val schemaVersion: String,
    public val activeSetId: String,
    public val curve: String,
    public val manifestFile: String,
    public val manifestAvailable: Boolean,
    public val checksumSource: String,
    public val generatedAt: String,
    public val artifacts: List<CircuitArtifact> = emptyList(),
    public val circuitSetIdentity: CircuitSetIdentity? = null
)
