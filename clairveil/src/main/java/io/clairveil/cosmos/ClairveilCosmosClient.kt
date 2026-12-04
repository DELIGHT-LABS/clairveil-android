package io.clairveil.cosmos

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.query.ClairveilCosmosApi
import io.clairveil.cosmos.query.HttpClairveilCosmosApi
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.cosmos.transaction.v2.CosmosV2Submitter
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.ClairveilStorage
import io.clairveil.wallet.ClairveilWallet

/** Cosmos transport/signing only. All privacy workflows use the shared, V2-only wallet. */
public class ClairveilCosmosClient(
    private val config: ClairveilCosmosConfig,
    private val signer: CosmosClairveilSigner,
    public val queries: ClairveilCosmosApi = HttpClairveilCosmosApi(config)
) {
    public fun wallet(network: V2RuntimeTrust, material: PrivacyMaterial, storage: ClairveilStorage, proving: ClairveilProving): ClairveilWallet {
        require(config.chainId == network.chainId)
        fun decode(address: String): ByteArray {
            val (prefix, bytes) = Bech32.decode(address)
            require(prefix == config.accountPrefix && bytes.size in 1..255 && Bech32.encode(prefix, bytes) == address)
            return bytes
        }
        return ClairveilWallet(
            network,
            queries,
            material,
            storage,
            proving,
            ::decode,
            { decode(signer.address(config.accountPrefix)) },
            { snapshots -> CosmosV2Submitter(config, queries, signer, snapshots).walletSubmitter() }
        )
    }
}
