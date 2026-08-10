package io.clairveil.prover

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException

public enum class ClairveilProverHttpErrorCode(public val wireValue: String) {
    INVALID_REQUEST("invalid_request"),
    METHOD_NOT_ALLOWED("method_not_allowed"),
    NOT_FOUND("not_found"),
    UNAUTHORIZED("unauthorized"),
    UNAVAILABLE("unavailable"),
    PROOF_FAILED("proof_failed"),
    BUSY("busy");

    public companion object {
        internal fun fromWireValue(value: String): ClairveilProverHttpErrorCode? =
            entries.firstOrNull { it.wireValue == value }
    }
}

public data class ClairveilProverHttpError(
    public val version: String,
    public val code: ClairveilProverHttpErrorCode,
    public val message: String,
    public val retryable: Boolean
) {
    init {
        require(version == ERROR_RESPONSE_VERSION) { "Unsupported prover error response version $version" }
        require(message.isNotBlank()) { "Prover error message must not be blank" }
        require(retryable == (code == ClairveilProverHttpErrorCode.BUSY)) {
            "Only busy prover errors must be retryable"
        }
    }

    public companion object {
        public const val ERROR_RESPONSE_VERSION: String = "v1"
    }
}

public class ClairveilProverHttpException(
    public val statusCode: Int,
    public val error: ClairveilProverHttpError
) : ClairveilException(
    code = error.toClairveilErrorCode(),
    message = "Prover request failed with HTTP $statusCode (${error.code.wireValue}): ${error.message}"
) {
    public val retryable: Boolean get() = error.retryable
}

private fun ClairveilProverHttpError.toClairveilErrorCode(): ClairveilErrorCode = when (code) {
    ClairveilProverHttpErrorCode.INVALID_REQUEST -> ClairveilErrorCode.INVALID_PAYLOAD
    ClairveilProverHttpErrorCode.PROOF_FAILED -> ClairveilErrorCode.CRYPTOGRAPHY_FAILED
    ClairveilProverHttpErrorCode.METHOD_NOT_ALLOWED,
    ClairveilProverHttpErrorCode.NOT_FOUND,
    ClairveilProverHttpErrorCode.UNAUTHORIZED,
    ClairveilProverHttpErrorCode.UNAVAILABLE,
    ClairveilProverHttpErrorCode.BUSY -> ClairveilErrorCode.NETWORK_ERROR
}
