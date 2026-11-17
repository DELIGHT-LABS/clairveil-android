package io.clairveil.evm.signing

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import org.bouncycastle.crypto.digests.KeccakDigest
import java.math.BigInteger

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
        if (signature.size != 65) {
            throw ClairveilException(ClairveilErrorCode.INVALID_BYTES, "EVM legacy transaction signature must be 65 bytes, got ${signature.size}")
        }
        val recovery = signature[64].toInt() and 0xff
        val recoveryId = if (recovery >= 27) recovery - 27 else recovery
        if (recoveryId !in 0..1) {
            throw ClairveilException(ClairveilErrorCode.INVALID_BYTES, "Invalid EVM legacy transaction recovery id $recovery")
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
        if (value.signum() < 0) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "RLP integer must not be negative")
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
