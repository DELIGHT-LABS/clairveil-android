package io.clairveil.prover

public enum class ClairveilProverHttpErrorCode(public val wireValue: String, internal val statuses: Set<Int>) {
    INVALID_REQUEST("invalid_request", setOf(400, 413, 415)),
    METHOD_NOT_ALLOWED("method_not_allowed", setOf(405)),
    NOT_FOUND("not_found", setOf(404)),
    UNAUTHORIZED("unauthorized", setOf(401)),
    UNAVAILABLE("unavailable", setOf(503)),
    PROOF_FAILED("proof_failed", setOf(500)),
    BUSY("busy", setOf(429))
}
