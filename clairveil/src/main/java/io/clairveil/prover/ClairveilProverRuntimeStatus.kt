package io.clairveil.prover

public data class ClairveilProverRuntimeStatus(
    public val version: String,
    public val status: String,
    public val service: String,
    public val artifactDir: String = "",
    public val preflightMode: String = "",
    public val readinessRole: String = "",
    public val authEnabled: Boolean = false,
    public val routes: Set<String> = emptySet(),
    public val circuits: Set<String> = emptySet(),
    public val error: String = ""
) {
    init {
        require(version == "v1" && status in setOf("ok", "ready", "unavailable") && service == "clairveil-proverd")
        require(routes.all { it.startsWith('/') })
    }
    public val isReady: Boolean get() = status == "ready"
    public val supportsAuditField: Boolean get() = "/v2/prover/audit-field" in routes
}
