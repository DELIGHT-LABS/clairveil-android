package io.clairveil.core

public enum class ClairveilErrorCode {
    INVALID_BYTES,
    INVALID_HEX,
    INVALID_ADDRESS,
    INVALID_AMOUNT,
    INVALID_NOTE,
    INVALID_PAYLOAD,
    INVALID_EVENT,
    INVALID_CURSOR,
    CRYPTOGRAPHY_FAILED,
    PROVER_PAYLOAD_HASH_MISMATCH,
    MALFORMED_RESPONSE,
    NETWORK_ERROR,
    UNSUPPORTED_OPERATION,
    UNSUPPORTED_SCAN_FORMAT,
    UNSUPPORTED_VIEW_TAG_VERSION,
    INVALID_DISCLOSURE,
    DISCLOSURE_DIGEST_MISMATCH,
    INVALID_PROVER_RESPONSE,
    QUERY_UNAVAILABLE,
    SCHEMA_VALIDATION_FAILED
}

public open class ClairveilException(
    public val code: ClairveilErrorCode,
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

internal fun clairveilRequire(
    condition: Boolean,
    code: ClairveilErrorCode,
    lazyMessage: () -> String
) {
    if (!condition) {
        throw ClairveilException(code, lazyMessage())
    }
}

internal fun clairveilError(
    code: ClairveilErrorCode,
    message: String,
    cause: Throwable? = null
): Nothing = throw ClairveilException(code, message, cause)
