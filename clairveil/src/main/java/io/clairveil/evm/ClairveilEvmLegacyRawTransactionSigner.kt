package io.clairveil.evm

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.clairveilRequire
import org.bouncycastle.crypto.digests.KeccakDigest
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
            clairveilRequire(value.signum() >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                "EVM legacy transaction $name must not be negative"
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

public object ClairveilEvmLegacyRawTransactionSigner {
    public fun signingPayload(transaction: ClairveilEvmLegacyTransaction): ByteArray =
        rlpList(
            listOf(
                rlpInteger(transaction.nonce),
                rlpInteger(transaction.gasPrice),
                rlpInteger(transaction.gasLimit),
                rlpBytes(transaction.toAddressBytes()),
                rlpInteger(transaction.valueWei),
                rlpBytes(transaction.data),
                rlpInteger(transaction.chainId),
                rlpBytes(ByteArray(0)),
                rlpBytes(ByteArray(0))
            )
        )

    public fun signingHash(transaction: ClairveilEvmLegacyTransaction): ByteArray =
        keccak256(signingPayload(transaction))

    public fun sign(
        transaction: ClairveilEvmLegacyTransaction,
        signHash: (ByteArray) -> ByteArray
    ): ByteArray = encodeSigned(
        transaction = transaction,
        signature = signHash(signingHash(transaction))
    )

    public fun encodeSigned(
        transaction: ClairveilEvmLegacyTransaction,
        signature: ByteArray
    ): ByteArray {
        clairveilRequire(signature.size == 65, ClairveilErrorCode.INVALID_BYTES) {
            "EVM legacy transaction signature must be 65 bytes, got ${signature.size}"
        }
        val recovery = signature[64].toInt() and 0xff
        val recoveryId = if (recovery >= 27) recovery - 27 else recovery
        clairveilRequire(recoveryId in 0..1, ClairveilErrorCode.INVALID_BYTES) {
            "Invalid EVM legacy transaction recovery id $recovery"
        }
        val v = transaction.chainId
            .multiply(BigInteger.valueOf(2L))
            .add(BigInteger.valueOf(35L + recoveryId))
        return rlpList(
            listOf(
                rlpInteger(transaction.nonce),
                rlpInteger(transaction.gasPrice),
                rlpInteger(transaction.gasLimit),
                rlpBytes(transaction.toAddressBytes()),
                rlpInteger(transaction.valueWei),
                rlpBytes(transaction.data),
                rlpInteger(v),
                rlpInteger(BigInteger(1, signature.copyOfRange(0, 32))),
                rlpInteger(BigInteger(1, signature.copyOfRange(32, 64)))
            )
        )
    }

    private fun rlpInteger(value: BigInteger): ByteArray {
        clairveilRequire(value.signum() >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "RLP integer must not be negative"
        }
        return rlpBytes(value.toUnsignedBytes())
    }

    private fun rlpBytes(value: ByteArray): ByteArray {
        if (value.size == 1 && (value[0].toInt() and 0xff) < 0x80) return value
        return rlpWithLength(0x80, value)
    }

    private fun rlpList(items: List<ByteArray>): ByteArray =
        rlpWithLength(0xc0, items.fold(ByteArray(0)) { acc, item -> acc + item })

    private fun rlpWithLength(
        offset: Int,
        payload: ByteArray
    ): ByteArray {
        if (payload.size <= 55) return byteArrayOf((offset + payload.size).toByte()) + payload
        val lengthBytes = BigInteger.valueOf(payload.size.toLong()).toUnsignedBytes()
        return byteArrayOf((offset + 55 + lengthBytes.size).toByte()) + lengthBytes + payload
    }

    private fun BigInteger.toUnsignedBytes(): ByteArray {
        if (signum() == 0) return ByteArray(0)
        return toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    }

    private fun keccak256(value: ByteArray): ByteArray {
        val digest = KeccakDigest(256)
        digest.update(value, 0, value.size)
        return ByteArray(32).also { digest.doFinal(it, 0) }
    }
}
