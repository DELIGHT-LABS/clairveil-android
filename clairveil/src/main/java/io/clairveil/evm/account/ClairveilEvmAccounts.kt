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

    /** Restores a wallet created with raw Keccak signing and a recoverable secp256k1 signature (r || s || parity). */
    public fun deriveFromRecoverableRootSignature(
        evmAddress: String,
        transparentPublicKey: ByteArray,
        rootSignature: ByteArray,
        accountPrefix: String,
        shieldedAddressPrefix: String,
        core: ClairveilCore = ClairveilCore()
    ): PrivacyMaterial {
        val account = accountAddressFromEvmAddress(evmAddress, accountPrefix)
        val message = ClairveilCore.buildRootSigningMessage(account, transparentPublicKey)
        val signature = EvmRootSignature.checkedBytes(evmAddress, transparentPublicKey, message, rootSignature)
        return try { derive(account, transparentPublicKey, signature, shieldedAddressPrefix, core) } finally { signature.fill(0) }
    }

    /** Original Android r || s derivation. Its output must not change for previously provisioned wallets. */
    public fun deriveFromRootSignature(
        evmAddress: String,
        transparentPublicKey: ByteArray,
        rootSignature: ByteArray,
        accountPrefix: String,
        shieldedAddressPrefix: String,
        core: ClairveilCore = ClairveilCore()
    ): PrivacyMaterial {
        val accountAddress = accountAddressFromEvmAddress(evmAddress, accountPrefix)
        val compact = if (rootSignature.size == 65) rootSignature.copyOf(64) else rootSignature.copyOf()
        return try { derive(accountAddress, transparentPublicKey, compact, shieldedAddressPrefix, core) } finally { compact.fill(0) }
    }

    private fun derive(accountAddress: String, publicKey: ByteArray, signature: ByteArray, shieldedAddressPrefix: String, core: ClairveilCore): PrivacyMaterial {
        val rootSeed = ClairveilCore.computeRootSeed(accountAddress, publicKey, signature)
        return try {
            RootSeed.fromBytes(rootSeed).use { core.derivePrivacyMaterial(it, shieldedAddressPrefix, accountAddress) }
        } finally { rootSeed.fill(0) }
    }
}
