package io.clairveil.sample.wallet

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.sample.data.SampleCrypto
import org.bouncycastle.crypto.digests.RIPEMD160Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.math.ec.ECAlgorithms
import java.math.BigInteger

/** App-owned disposable key signer. Never use these JVM private-key operations for production custody. */
internal class DevelopmentSigner(private val key: SecretBytes32) : CosmosClairveilSigner, AutoCloseable {
    private val curve = CustomNamedCurves.getByName("secp256k1")
    private val domain = ECDomainParameters(curve.curve, curve.g, curve.n, curve.h)
    private val pub = key.useBytes { raw ->
        val scalar = BigInteger(1, raw)
        require(scalar.signum() > 0 && scalar < curve.n) { "Invalid development key" }
        curve.g.multiply(scalar).normalize().getEncoded(true)
    }
    override suspend fun address(prefix: String): String {
        val digest = RIPEMD160Digest()
        val hash = SampleCrypto.sha256(pub)
        digest.update(hash, 0, hash.size)
        return Bech32.encode(prefix, ByteArray(20).also { digest.doFinal(it, 0) })
    }
    fun evmAddress(): String {
        val uncompressed = curve.curve.decodePoint(pub).getEncoded(false)
        return "0x" + Hex.encode(SampleCrypto.keccak256(uncompressed.copyOfRange(1, 65)).copyOfRange(12, 32))
    }

    fun signEvmHash(hash: ByteArray): ByteArray = key.useBytes { raw ->
        require(hash.size == 32)
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(BigInteger(1, raw), domain))
        val (r, originalS) = signer.generateSignature(hash)
        val s = minOf(originalS, curve.n - originalS)
        // Recover the nonce point from sR = zG + rQ, using the normalized s.
        val point = ECAlgorithms.sumOfTwoMultiplies(
            curve.g,
            BigInteger(1, hash),
            curve.curve.decodePoint(pub),
            r
        ).multiply(s.modInverse(curve.n)).normalize()
        require(point.affineXCoord.toBigInteger() == r)
        fixed(r) + fixed(s) + byteArrayOf(if (point.affineYCoord.testBitZero()) 1 else 0)
    }

    fun marooMaterial(): PrivacyMaterial {
        val address = Bech32.encode("maroo", Hex.decode(evmAddress()))
        val signature = signEvmHash(SampleCrypto.keccak256(ClairveilCore.buildRootSigningMessage(address, pub)))
        val seed = try { ClairveilCore.computeRootSeed(address, pub, signature) } finally { signature.fill(0) }
        return try {
            RootSeed.fromBytes(seed).use {
                ClairveilCore().derivePrivacyMaterial(it, "clairs", address)
            }
        } finally { seed.fill(0) }
    }
    override suspend fun publicKey(): ByteArray = pub.copyOf()
    override suspend fun signDirect(signDocBytes: ByteArray): ByteArray = signBytes(signDocBytes)
    fun signRootMessage(message: ByteArray): ByteArray = signBytes(message)
    private fun signBytes(message: ByteArray): ByteArray = key.useBytes {
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(BigInteger(1, it), domain))
        val signature = signer.generateSignature(SampleCrypto.sha256(message))
        fixed(signature[0]) + fixed(minOf(signature[1], curve.n - signature[1]))
    }
    override fun close() { key.close() }
    private fun fixed(value: BigInteger): ByteArray = value.toByteArray().takeLast(32).toByteArray().let { ByteArray(32 - it.size) + it }
}
