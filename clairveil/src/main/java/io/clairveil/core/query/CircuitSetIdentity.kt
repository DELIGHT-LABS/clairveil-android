package io.clairveil.core.query

public data class CircuitSetIdentity(
    public val schemaVersion: String,
    public val circuitSetId: String,
    public val curve: String,
    public val circuits: List<CircuitIdentity> = emptyList()
)
