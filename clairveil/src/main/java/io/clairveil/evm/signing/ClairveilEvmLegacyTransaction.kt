package io.clairveil.evm.signing

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.evm.address.ClairveilEvmAddressCodec
import java.math.BigInteger

public data class ClairveilEvmLegacyTransaction(
    public val chainId: BigInteger,
    public val nonce: BigInteger,
    public val gasPrice: BigInteger,
    public val gasLimit: BigInteger,
    public val toAddress: String,
    public val valueWei: BigInteger = BigInteger.ZERO,
    public val data: ByteArray = ByteArray(0)
) {
    init {
        requireNonNegative("chainId", chainId)
        requireNonNegative("nonce", nonce)
        requireNonNegative("gasPrice", gasPrice)
        requireNonNegative("gasLimit", gasLimit)
        requireNonNegative("valueWei", valueWei)
        ClairveilEvmAddressCodec.evmAddressBytes(toAddress)
    }

    public constructor(
        chainId: Long,
        nonce: BigInteger,
        gasPrice: BigInteger,
        gasLimit: BigInteger,
        toAddress: String,
        valueWei: BigInteger = BigInteger.ZERO,
        data: ByteArray = ByteArray(0)
    ) : this(
        chainId = BigInteger.valueOf(chainId),
        nonce = nonce,
        gasPrice = gasPrice,
        gasLimit = gasLimit,
        toAddress = toAddress,
        valueWei = valueWei,
        data = data
    )

    public fun toAddressBytes(): ByteArray = ClairveilEvmAddressCodec.evmAddressBytes(toAddress)

    private companion object {
        fun requireNonNegative(
            name: String,
            value: BigInteger
        ) {
            if (value.signum() < 0) {
                throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "EVM legacy transaction $name must not be negative")
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        other is ClairveilEvmLegacyTransaction &&
            chainId == other.chainId &&
            nonce == other.nonce &&
            gasPrice == other.gasPrice &&
            gasLimit == other.gasLimit &&
            toAddress == other.toAddress &&
            valueWei == other.valueWei &&
            data.contentEquals(other.data)

    override fun hashCode(): Int {
        var result = chainId.hashCode()
        result = 31 * result + nonce.hashCode()
        result = 31 * result + gasPrice.hashCode()
        result = 31 * result + gasLimit.hashCode()
        result = 31 * result + toAddress.hashCode()
        result = 31 * result + valueWei.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}
