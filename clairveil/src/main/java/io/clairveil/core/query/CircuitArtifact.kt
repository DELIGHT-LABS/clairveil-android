package io.clairveil.core.query

public data class CircuitArtifact(
    public val circuitId: String,
    public val artifactType: String,
    public val filename: String,
    public val checksumEnv: String,
    public val sha256: String
)
