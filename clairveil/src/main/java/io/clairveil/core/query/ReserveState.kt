package io.clairveil.core.query

public data class ReserveState(
    public val denom: String,
    public val moduleBalance: String,
    public val totalDeposited: String,
    public val totalWithdrawn: String,
    public val expectedModuleBalance: String,
    public val invariantHolds: Boolean
)
