package io.clairveil.prover

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

public class ClairveilProverHttpException(public val statusCode: Int, public val error: ClairveilProverHttpError) :
    ClairveilException(
        when (error.code) {
            ClairveilProverHttpErrorCode.INVALID_REQUEST -> ClairveilErrorCode.INVALID_PAYLOAD
            ClairveilProverHttpErrorCode.PROOF_FAILED -> ClairveilErrorCode.CRYPTOGRAPHY_FAILED
            else -> ClairveilErrorCode.NETWORK_ERROR
        },
        "Prover request rejected: HTTP $statusCode (${error.code.wireValue})"
    ) {
    public val retryable: Boolean get() = error.retryable
}
