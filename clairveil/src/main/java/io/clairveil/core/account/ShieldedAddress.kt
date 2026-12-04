package io.clairveil.core.account

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32

public class ShieldedAddress(
    public val prefix: String,
    public val version: Int,
    public val encryptionPublicKey: Bytes32,
    spendTag: ByteArray,
    viewTag: ByteArray,
    public val encoded: String,
    public val spendPublicKey: ShieldedPublicKey? = null,
    public val viewPublicKey: ShieldedPublicKey? = null
) {
    private val spendTagBytes = spendTag.copyOf()
    private val viewTagBytes = viewTag.copyOf()
    public val spendTag: ByteArray get() = spendTagBytes.copyOf()
    public val viewTag: ByteArray get() = viewTagBytes.copyOf()

    init {
        clairveilRequire(spendTagBytes.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "Spend tag must be 16 bytes"
        }
        clairveilRequire(viewTagBytes.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "View tag must be 16 bytes"
        }
    }

    override fun toString(): String = encoded

    override fun equals(other: Any?): Boolean =
        other is ShieldedAddress && encoded == other.encoded

    override fun hashCode(): Int = encoded.hashCode()
}
