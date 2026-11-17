package io.clairveil.core.query

public data class DisclosureConfig(
    public val payloadVersion: String,
    public val auditDisclosureRequired: Boolean,
    public val supportedUserPolicies: List<String>,
    public val supportedUserModes: List<String>
)
