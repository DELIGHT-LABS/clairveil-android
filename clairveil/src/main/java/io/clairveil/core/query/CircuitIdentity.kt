package io.clairveil.core.query

public data class CircuitIdentity(
    public val circuitId: String,
    public val verifyingKeySha256: String,
    public val publicInputSchemaSha256: String
)
