package io.clairveil.evm

import io.clairveil.core.Bech32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.Hex
import io.clairveil.core.RootSeed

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
    ): ClairveilEvmAccount {
        val accountAddress = accountAddressFromEvmAddress(evmAddress, accountPrefix)
        val message = ClairveilCore.buildRootSigningMessage(accountAddress, transparentPublicKey)
        val normalizedSignature = normalizeRootSignature(rootSignature)
        val rootSeed = ClairveilCore.computeRootSeed(accountAddress, transparentPublicKey, normalizedSignature)
        val material = core.derivePrivacyMaterial(
            rootSeed = RootSeed.fromBytes(rootSeed),
            addressPrefix = shieldedAddressPrefix,
            context = accountAddress
        )
        return ClairveilEvmAccount(
            transparentAddress = normalizeEvmAddress(evmAddress),
            transparentPublicKey = transparentPublicKey.copyOf(),
            accountAddress = accountAddress,
            rootSigningMessage = message,
            rootSignature = normalizedSignature.copyOf(),
            material = material
        )
    }

    private fun normalizeEvmAddress(value: String): String =
        "0x${Hex.encode(Hex.decode(value).asEvmAddressBytes("evmAddress"))}"

    private fun normalizeRootSignature(value: ByteArray): ByteArray =
        if (value.size == 65) value.copyOf(64) else value.copyOf()
}
