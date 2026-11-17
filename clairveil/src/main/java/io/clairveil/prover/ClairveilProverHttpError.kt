package io.clairveil.prover

public data class ClairveilProverHttpError(public val version: String, public val code: ClairveilProverHttpErrorCode, public val message: String, public val retryable: Boolean) {
    init {
        require(version == "v1" && message.isNotBlank())
        require(retryable == (code == ClairveilProverHttpErrorCode.BUSY))
    }
}
