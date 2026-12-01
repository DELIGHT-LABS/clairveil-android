package io.clairveil.cosmos.account

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.encoding.Bech32
import org.bouncycastle.crypto.digests.RIPEMD160Digest
import java.security.MessageDigest

public object ClairveilCosmosAccounts {
    public fun accountAddressFromPublicKey(
        transparentPublicKey: ByteArray,
        accountPrefix: String
    ): String {
        require(transparentPublicKey.isNotEmpty()) { "transparentPublicKey must not be empty" }
        require(accountPrefix.isNotBlank()) { "accountPrefix must not be blank" }
        val addressBytes = ripemd160(MessageDigest.getInstance("SHA-256").digest(transparentPublicKey))
        return Bech32.encode(accountPrefix, addressBytes)
    }

    public fun rootSigningMessageForPublicKey(
        transparentPublicKey: ByteArray,
        accountPrefix: String
    ): ByteArray {
        return ClairveilCore.buildRootSigningMessage(
            address = accountAddressFromPublicKey(transparentPublicKey, accountPrefix),
            transparentPubKey = transparentPublicKey
        )
    }

    public fun deriveFromRootSignature(
        transparentPublicKey: ByteArray,
        rootSignature: ByteArray,
        accountPrefix: String,
        shieldedAddressPrefix: String,
        chainId: String,
        core: ClairveilCore = ClairveilCore()
    ): PrivacyMaterial {
        val transparentAddress = accountAddressFromPublicKey(transparentPublicKey, accountPrefix)
        val normalizedSignature = normalizeRootSignature(rootSignature)
        val rootSeed = try {
            ClairveilCore.computeRootSeed(transparentAddress, transparentPublicKey, normalizedSignature)
        } finally { normalizedSignature.fill(0) }
        return try {
            RootSeed.fromBytes(rootSeed).use { core.derivePrivacyMaterial(it, shieldedAddressPrefix, chainId) }
        } finally { rootSeed.fill(0) }
    }

    private fun normalizeRootSignature(value: ByteArray): ByteArray =
        if (value.size == 65) value.copyOf(64) else value.copyOf()

    private fun ripemd160(input: ByteArray): ByteArray {
        val digest = RIPEMD160Digest()
        digest.update(input, 0, input.size)
        return ByteArray(20).also { digest.doFinal(it, 0) }
    }
}
