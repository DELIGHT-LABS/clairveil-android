package io.clairveil.core.account

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32

internal class PrivacyIdentityDeriver {
    internal fun derivePrivacyMaterial(rootSeed: RootSeed, addressPrefix: String = "clairs", context: String = "clairveil"): PrivacyMaterial {
        val seed = rootSeed.toByteArray()
        val temporary = mutableListOf<SecretBytes32>()
        fun secret(bytes: ByteArray): SecretBytes32 =
            try { SecretBytes32.from(bytes).also(temporary::add) } finally { bytes.fill(0) }
        try {
            clairveilRequire(seed.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_BYTES) { "Go-compatible root seed must be 32 bytes" }
            val spend = GoClairveilCompat.deriveSpendScalar(seed)
            val view = GoClairveilCompat.deriveViewScalar(seed)
            val disclosure = GoClairveilCompat.deriveDisclosureScalar(seed)
            val spendPublic = GoClairveilCompat.derivePublicKey(spend)
            val viewPublic = GoClairveilCompat.derivePublicKey(view)
            val disclosurePublic = GoClairveilCompat.derivePublicKey(disclosure)
            val address = ShieldedAddressCodec.encode(addressPrefix, spendPublic, viewPublic)
            val fingerprint = Bytes32.from(CryptoPrimitives.sha256("clairveil.root-fingerprint.v1".encodeToByteArray(), seed))
            return PrivacyMaterial(
                rootSeed = secret(seed),
                rootFingerprint = fingerprint,
                spendKey = secret(GoClairveilCompat.scalarBytes(spend)),
                viewKey = secret(GoClairveilCompat.scalarBytes(view)),
                disclosureKey = secret(GoClairveilCompat.scalarBytes(disclosure)),
                disclosurePublicKey = disclosurePublic.toPublicKey(GoClairveilCompat.encodePoint(disclosurePublic)),
                encryptionPublicKey = address.encryptionPublicKey,
                shieldedAddress = address
            )
        } finally {
            temporary.forEach(SecretBytes32::close)
            seed.fill(0)
        }
    }
}
