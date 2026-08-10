package io.clairveil.prover

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException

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
        require(version == "v1") { "Unsupported prover status version $version" }
        require(status in VALID_STATUSES) { "Unsupported prover runtime status $status" }
        require(service == SERVICE_NAME) { "Unexpected prover service $service" }
        require(routes.all { it.startsWith('/') }) { "Prover runtime routes must be absolute paths" }
    }

    public val isReady: Boolean get() = status == STATUS_READY
    public val supportsDeposit: Boolean get() = DEPOSIT_ROUTE in routes
    public val supportsTransfer: Boolean get() = TRANSFER_ROUTE in routes
    public val supportsWithdraw: Boolean get() = WITHDRAW_ROUTE in routes
    public val supportsBatchTransfer: Boolean get() = BATCH_TRANSFER_ROUTE in routes

    public fun requireRoute(route: String) {
        if (route !in routes) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil prover runtime does not advertise route $route"
            )
        }
    }

    public companion object {
        public const val SERVICE_NAME: String = "clairveil-proverd"
        public const val STATUS_OK: String = "ok"
        public const val STATUS_READY: String = "ready"
        public const val STATUS_UNAVAILABLE: String = "unavailable"
        public const val DEPOSIT_ROUTE: String = "/v1/prover/deposit"
        public const val TRANSFER_ROUTE: String = "/v1/prover/transfer"
        public const val WITHDRAW_ROUTE: String = "/v1/prover/withdraw"
        public const val BATCH_TRANSFER_ROUTE: String = "/v1/proofs/batch-transfer"

        private val VALID_STATUSES: Set<String> = setOf(STATUS_OK, STATUS_READY, STATUS_UNAVAILABLE)
    }
}
