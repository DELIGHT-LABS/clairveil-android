package io.clairveil.sample.maroo

import io.clairveil.core.asset.AssetId
import io.clairveil.evm.abi.RecoverableEvmV2AbiAdapter

internal typealias MarooAdapterFactory = (Long, String, String, AssetId) -> RecoverableEvmV2AbiAdapter

internal object MarooDeployments {
    private const val PRECOMPILE = "0x100000000000000000000000000000000000000b"
    const val TESTNET_CHAIN = "maroo-testnet-1"
    val testnetAsset = AssetId("atokrw")
    val available get() = sampleMarooAdapter != null

    fun requireAdapter(): MarooAdapterFactory = checkNotNull(sampleMarooAdapter) {
        "This sample build has no Maroo ABI adapter. Build with -PclairveilSampleMarooAdapterDir (see app/README.md)."
    }

    val local by lazy { requireAdapter()(815, "maroo-1", PRECOMPILE, AssetId("aokrw")) }
    val testnet by lazy { requireAdapter()(450815, TESTNET_CHAIN, PRECOMPILE, testnetAsset) }
}
