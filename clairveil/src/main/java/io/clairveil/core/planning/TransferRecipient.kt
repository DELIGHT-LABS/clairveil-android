package io.clairveil.core.planning

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId

public data class TransferRecipient(
    public val address: ShieldedAddress,
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val memo: String? = null
) {
    init {
        Amount128.fromBaseUnits(amount)
    }
}
