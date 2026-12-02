package io.clairveil.evm.account

import io.clairveil.evm.address.ClairveilEvmAddressCodec
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.jcajce.provider.digest.Keccak
import org.bouncycastle.math.ec.ECAlgorithms
import java.math.BigInteger

internal object EvmRootSignature {
    private val curve = CustomNamedCurves.getByName("secp256k1")

    fun checkedBytes(address: String, publicKey: ByteArray, message: ByteArray, signature: ByteArray): ByteArray {
        require(publicKey.size == 33 && publicKey[0].toInt() in 2..3) { "Expected a compressed secp256k1 public key" }
        require(signature.size == 65) { "Expected a recoverable 65-byte root signature" }
        val parity = when (val v = signature[64].toInt() and 255) {
            0, 1 -> v
            27, 28 -> v - 27
            else -> throw IllegalArgumentException("Invalid root signature recovery ID")
        }
        val key = curve.curve.decodePoint(publicKey)
        val encoded = key.getEncoded(false)
        val digest = Keccak.Digest256()
        digest.update(encoded, 1, 64)
        require(digest.digest().copyOfRange(12, 32).contentEquals(ClairveilEvmAddressCodec.evmAddressBytes(address))) {
            "Root public key does not match the EVM address"
        }
        val r = scalar(signature, 0)
        val s = scalar(signature, 32)
        require(r.signum() > 0 && r < curve.n && s.signum() > 0 && s <= curve.n.shiftRight(1)) { "Invalid canonical root signature" }
        // For raw Keccak signing, sR = zG + rQ. Verify the signer and parity before deriving a new wallet.
        val z = BigInteger(1, digest.digest(message))
        val point = ECAlgorithms.sumOfTwoMultiplies(curve.g, z, key, r).multiply(s.modInverse(curve.n)).normalize()
        require(!point.isInfinity && point.affineXCoord.toBigInteger() == r && point.affineYCoord.testBitZero() == (parity == 1)) {
            "Root signature does not match the account and raw root signing message"
        }
        return signature.copyOf().also { it[64] = parity.toByte() }
    }

    private fun scalar(bytes: ByteArray, offset: Int): BigInteger {
        val copy = bytes.copyOfRange(offset, offset + 32)
        return try { BigInteger(1, copy) } finally { copy.fill(0) }
    }
}
