package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

public interface PrivacyHttpTransport {
    public suspend fun get(url: String, timeoutMillis: Long): String
    public suspend fun postJson(url: String, body: String, timeoutMillis: Long): String
    public suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "Snapshot-height GET transport is required")
    public suspend fun postJsonAtHeight(url: String, body: String, height: Long, timeoutMillis: Long): String =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "Snapshot-height POST transport is required")
}
