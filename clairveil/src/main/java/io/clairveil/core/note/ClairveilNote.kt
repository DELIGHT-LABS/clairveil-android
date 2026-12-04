package io.clairveil.core.note

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.note.v2.V2NoteIdentity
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

    // Not a constructor property: public copy() never carries validation across changed note fields.
    @Volatile private var identity: V2NoteIdentity? = null

    @JvmSynthetic
    internal fun verifiedIdentity(): V2NoteIdentity = identity ?: synchronized(this) {
        identity ?: V2NoteCodec.verifyOrigin(this).also { identity = it }
    }

    @JvmSynthetic
    internal fun withMetadata(asset: AssetId = assetId, origin: NoteSource? = source): ClairveilNote {
        if (asset == assetId && origin == source) return this
        require(asset.value == GoClairveilCompat.denomFromAssetField(assetField) || GoClairveilCompat.assetIdField(asset.value) == assetField) { "Note asset metadata mismatch" }
        return copy(assetId = asset, source = origin).also { it.identity = identity }
    }

    override fun toString(): String = "ClairveilNote(<redacted>)"
}
