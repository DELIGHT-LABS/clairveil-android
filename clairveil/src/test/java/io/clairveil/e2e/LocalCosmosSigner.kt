package io.clairveil.e2e

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import org.bouncycastle.crypto.digests.RIPEMD160Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import java.math.BigInteger

/** Disposable localnet signer, deliberately outside the SDK's production sources. */
internal class LocalCosmosSigner(privateHex: String, expectedAddress: String) : CosmosClairveilSigner {
    private val curve = CustomNamedCurves.getByName("secp256k1")
    private val domain = ECDomainParameters(curve.curve, curve.g, curve.n, curve.h)
    private val secret = BigInteger(1, Hex.decode(privateHex))
    private val public = curve.g.multiply(secret).normalize().getEncoded(true)
    var signatures = 0
        private set

    init { require(secret.signum() > 0 && secret < curve.n && Bech32.encode("clair", addressBytes()) == expectedAddress) }

    override suspend fun address(prefix: String): String = Bech32.encode(prefix, addressBytes())
    override suspend fun publicKey(): ByteArray = public.copyOf()
    override suspend fun signDirect(signDocBytes: ByteArray): ByteArray {
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(secret, domain))
        val values = signer.generateSignature(CryptoPrimitives.sha256(signDocBytes))
        val lowS = minOf(values[1], curve.n - values[1])
        signatures++
        return fixed(values[0]) + fixed(lowS)
    }

    private fun addressBytes(): ByteArray {
        val digest = RIPEMD160Digest()
        val hash = CryptoPrimitives.sha256(public)
        digest.update(hash, 0, hash.size)
        return ByteArray(20).also { digest.doFinal(it, 0) }
    }
    private fun fixed(value: BigInteger): ByteArray = value.toByteArray().takeLast(32).toByteArray().let { ByteArray(32 - it.size) + it }
}
