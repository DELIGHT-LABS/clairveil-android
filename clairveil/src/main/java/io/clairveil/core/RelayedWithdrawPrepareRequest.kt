package io.clairveil.core

public data class RelayedWithdrawPrepareRequest(
    public val amount: BaseUnits,
    public val transparentRecipient: String,
    public val material: PrivacyMaterial,
    public val expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
)
