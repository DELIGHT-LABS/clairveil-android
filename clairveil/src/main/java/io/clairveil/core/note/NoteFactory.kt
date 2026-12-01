package io.clairveil.core.note

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire

internal object NoteFactory {
    internal fun createNote(
        assetId: AssetId,
        amount: BaseUnits,
        recipient: ShieldedAddress,
        memo: String? = null,
        source: NoteSource? = null
    ): ClairveilNote {
        clairveilRequire(recipient.spendPublicKey != null, ClairveilErrorCode.INVALID_ADDRESS) { "Shielded address is missing a spend public key" }
        clairveilRequire(recipient.viewPublicKey != null, ClairveilErrorCode.INVALID_ADDRESS) { "Shielded address is missing a view public key" }
        val randomness = GoClairveilCompat.randomFieldElement()
        return ClairveilNote(
            assetId = assetId,
            amount = amount,
            recipient = recipient,
            memo = memo,
            source = source,
            assetField = GoClairveilCompat.assetIdField(assetId.value),
            randomness = randomness
        )
    }
}
