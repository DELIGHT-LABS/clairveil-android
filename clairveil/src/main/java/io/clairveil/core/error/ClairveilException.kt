package io.clairveil.core.error

public open class ClairveilException(
    public val code: ClairveilErrorCode,
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)
