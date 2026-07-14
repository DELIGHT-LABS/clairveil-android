package io.clairveil.cosmos

import io.clairveil.core.Bech32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.CryptoPrimitives
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import org.bouncycastle.crypto.digests.RIPEMD160Digest

public data class ClairveilCosmosAccount(
    public val transparentAddress: String,
    public val transparentPublicKey: ByteArray,
    public val rootSigningMessage: ByteArray,
    public val rootSignature: ByteArray,
    public val material: PrivacyMaterial
)

public object ClairveilCosmosAccounts {
    public fun accountAddressFromPublicKey(
        transparentPublicKey: ByteArray,
        accountPrefix: String
    ): String {
        require(transparentPublicKey.isNotEmpty()) { "transparentPublicKey must not be empty" }
        require(accountPrefix.isNotBlank()) { "accountPrefix must not be blank" }
        val addressBytes = ripemd160(CryptoPrimitives.sha256(transparentPublicKey))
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
    ): ClairveilCosmosAccount {
        val transparentAddress = accountAddressFromPublicKey(transparentPublicKey, accountPrefix)
        val rootSigningMessage = ClairveilCore.buildRootSigningMessage(transparentAddress, transparentPublicKey)
        val normalizedSignature = normalizeRootSignature(rootSignature)
        val rootSeed = ClairveilCore.computeRootSeed(transparentAddress, transparentPublicKey, normalizedSignature)
        return ClairveilCosmosAccount(
            transparentAddress = transparentAddress,
            transparentPublicKey = transparentPublicKey.copyOf(),
            rootSigningMessage = rootSigningMessage,
            rootSignature = normalizedSignature,
            material = core.derivePrivacyMaterial(
                rootSeed = RootSeed.fromBytes(rootSeed),
                addressPrefix = shieldedAddressPrefix,
                context = chainId
            )
        )
    }

    private fun normalizeRootSignature(value: ByteArray): ByteArray =
        if (value.size == 65) value.copyOf(64) else value.copyOf()

    private fun ripemd160(input: ByteArray): ByteArray {
        val digest = RIPEMD160Digest()
        digest.update(input, 0, input.size)
        return ByteArray(20).also { digest.doFinal(it, 0) }
    }
}
