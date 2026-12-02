package io.clairveil.sample.maroo

import io.clairveil.core.asset.AssetId
import io.clairveil.evm.abi.IPrivacyV2Abi

internal object MarooDeployments {
    private const val PRECOMPILE = "0x100000000000000000000000000000000000000b"
    val local = IPrivacyV2Abi(815, "maroo-1", PRECOMPILE, AssetId("aokrw"))
    val testnet = IPrivacyV2Abi(450815, "maroo-testnet-1", PRECOMPILE, AssetId("atokrw"))
}
