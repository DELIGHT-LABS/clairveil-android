package io.clairveil.core.note

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import java.math.BigInteger

public data class ClairveilNote(
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val recipient: ShieldedAddress,
    public val memo: String? = null,
    public val source: NoteSource? = null,
    public val assetField: BigInteger = GoClairveilCompat.assetIdField(assetId.value),
    public val randomness: BigInteger
) {
    public val receiverSpendPubKeyX: BigInteger get() = requireNotNull(recipient.spendPublicKey).x
    public val receiverSpendPubKeyY: BigInteger get() = requireNotNull(recipient.spendPublicKey).y
    public val receiverViewPubKeyX: BigInteger get() = requireNotNull(recipient.viewPublicKey).x
    public val receiverViewPubKeyY: BigInteger get() = requireNotNull(recipient.viewPublicKey).y
    init {
        Amount128.fromBaseUnits(amount)
        io.clairveil.core.encoding.v2.V2Encoding.field(randomness)
        io.clairveil.core.encoding.v2.V2Encoding.field(assetField)
        require(recipient.spendPublicKey != null && recipient.viewPublicKey != null)
        clairveilRequire(memo == null || memo.encodeToByteArray().size <= 128, ClairveilErrorCode.INVALID_NOTE) {
            "Note memo must be 128 bytes or smaller"
        }
    }
    override fun toString(): String = "ClairveilNote(<redacted>)"
}
