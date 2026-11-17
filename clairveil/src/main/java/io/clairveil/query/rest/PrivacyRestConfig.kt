package io.clairveil.query.rest

public data class PrivacyRestConfig(
    public val restEndpoint: String,
    public val chainId: String
) {
    init {
        require(restEndpoint.isNotBlank()) { "restEndpoint must not be blank" }
        require(chainId.isNotBlank()) { "chainId must not be blank" }
    }
}
