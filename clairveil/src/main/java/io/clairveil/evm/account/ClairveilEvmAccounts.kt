package io.clairveil.evm.account

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.evm.address.asEvmAddressBytes

public object ClairveilEvmAccounts {
    public fun accountAddressFromEvmAddress(evmAddress: String, accountPrefix: String): String {
        val bytes = Hex.decode(evmAddress).asEvmAddressBytes("evmAddress")
        return Bech32.encode(accountPrefix, bytes)
    }

    public fun rootSigningMessageForEvmAddress(
        evmAddress: String,
        transparentPublicKey: ByteArray,
        accountPrefix: String
    ): ByteArray {
        return ClairveilCore.buildRootSigningMessage(
            address = accountAddressFromEvmAddress(evmAddress, accountPrefix),
            transparentPubKey = transparentPublicKey
        )
    }

    public fun deriveFromRootSignature(
        evmAddress: String,
        transparentPublicKey: ByteArray,
        rootSignature: ByteArray,
        accountPrefix: String,
        shieldedAddressPrefix: String,
        core: ClairveilCore = ClairveilCore()
    ): PrivacyMaterial {
        val accountAddress = accountAddressFromEvmAddress(evmAddress, accountPrefix)
        val message = ClairveilCore.buildRootSigningMessage(accountAddress, transparentPublicKey)
        val normalizedSignature = normalizeRootSignature(rootSignature)
        val rootSeed = ClairveilCore.computeRootSeed(accountAddress, transparentPublicKey, normalizedSignature)
        val material = try {
            RootSeed.fromBytes(rootSeed).use { core.derivePrivacyMaterial(it, shieldedAddressPrefix, accountAddress) }
        } catch (error: Throwable) {
            normalizedSignature.fill(0)
            throw error
        } finally { rootSeed.fill(0) }
        normalizedSignature.fill(0)
        return material
    }

    private fun normalizeEvmAddress(value: String): String =
        "0x${Hex.encode(Hex.decode(value).asEvmAddressBytes("evmAddress"))}"

    private fun normalizeRootSignature(value: ByteArray): ByteArray =
        if (value.size == 65) value.copyOf(64) else value.copyOf()
}
