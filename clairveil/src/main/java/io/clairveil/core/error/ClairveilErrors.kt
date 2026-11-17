package io.clairveil.core.error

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
