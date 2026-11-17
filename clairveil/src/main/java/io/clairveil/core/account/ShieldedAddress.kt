package io.clairveil.core.account

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32

public class ShieldedAddress(
    public val prefix: String,
    public val version: Int,
    public val encryptionPublicKey: Bytes32,
    public val spendTag: ByteArray,
    public val viewTag: ByteArray,
    public val encoded: String,
    public val spendPublicKey: ShieldedPublicKey? = null,
    public val viewPublicKey: ShieldedPublicKey? = null
) {
    init {
        clairveilRequire(spendTag.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "Spend tag must be 16 bytes"
        }
        clairveilRequire(viewTag.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "View tag must be 16 bytes"
        }
    }

    override fun toString(): String = encoded

    override fun equals(other: Any?): Boolean =
        other is ShieldedAddress && encoded == other.encoded

    override fun hashCode(): Int = encoded.hashCode()
}
