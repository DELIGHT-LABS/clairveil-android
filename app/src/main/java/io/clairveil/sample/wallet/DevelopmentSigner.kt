package io.clairveil.sample.wallet

import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Bech32
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.sample.data.SampleCrypto
import org.bouncycastle.crypto.digests.RIPEMD160Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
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
