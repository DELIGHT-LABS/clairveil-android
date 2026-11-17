package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

/** HTTP status without logging a server-controlled response body or request. */
public class PrivacyHttpException(public val status: Int) :
    ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Privacy request failed with HTTP $status")
