package io.clairveil.core

public enum class DisclosurePlane(public val wireValue: String) {
    USER("user"),
    AUDIT("audit"),
    SELF_VIEW("self-view");

    public companion object {
        public fun fromWireValue(value: String): DisclosurePlane =
            values().firstOrNull { it.wireValue == value }
                ?: throw ClairveilException(
                    ClairveilErrorCode.INVALID_DISCLOSURE,
                    "Unsupported disclosure plane: $value"
                )
    }
}

public data class DisclosureV4Payload(
    public val version: String = ClairveilProtocol.DISCLOSURE_PAYLOAD_VERSION,
    public val plane: DisclosurePlane,
    public val policy: Int,
    public val outputIndex: Int,
    public val commitment: Bytes32,
    public val disclosureDigest: Bytes32? = null,
    public val amount: BaseUnits? = null,
    public val assetId: Bytes32? = null,
    public val assetDenom: String? = null,
    public val fromShieldedAddress: String? = null,
    public val toShieldedAddress: String? = null,
    public val disclosureBlinding: Bytes32? = null
) {
    init {
        clairveilRequire(version == ClairveilProtocol.DISCLOSURE_PAYLOAD_VERSION, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Unsupported disclosure payload version $version"
        }
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure output index must be non-negative"
        }
        clairveilRequire(amount == null || assetId != null, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure asset id must be present when amount is disclosed"
        }
        clairveilRequire(assetDenom.isNullOrBlank() || assetId != null, ClairveilErrorCode.INVALID_DISCLOSURE) {
            "Disclosure asset id must be present when asset denom is disclosed"
        }
    }

    public val disclosedFields: List<String>
        get() = buildList {
            if (amount != null) add("amount")
            if (fromShieldedAddress != null) add("from_shielded_address")
            if (toShieldedAddress != null) add("to_shielded_address")
        }
}

public data class DisclosureVerificationReport(
    public val verified: Boolean,
    public val localDisclosureDigestMatch: Boolean,
    public val assetDenomVerified: Boolean = false,
    public val onChainDisclosureDigestUsed: Boolean = false,
    public val onChainDisclosureDigestMatch: Boolean? = null
)

public data class DecodedDisclosureV4(
    public val payload: DisclosureV4Payload,
    public val verification: DisclosureVerificationReport
)
