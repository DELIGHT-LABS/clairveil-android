package io.clairveil.evm

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.evm.address.ClairveilEvmAddressCodec
import io.clairveil.evm.config.EvmPrivacyDeployment
import io.clairveil.evm.rpc.EvmRpcClient
import io.clairveil.evm.signing.EvmSigner
import io.clairveil.evm.transaction.v2.EvmV2AbiAdapter
import io.clairveil.evm.transaction.v2.EvmV2Submitter
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.ClairveilStorage
import io.clairveil.wallet.ClairveilWallet

public class ClairveilEvmClient(
    private val deployment: EvmPrivacyDeployment,
    private val rpc: EvmRpcClient,
    private val signer: EvmSigner,
    private val abi: EvmV2AbiAdapter,
    public val queries: ClairveilPrivacyReadApi
) {
    init { require(abi.abiId == deployment.abi) }
    public fun wallet(network: V2RuntimeTrust, material: PrivacyMaterial, storage: ClairveilStorage, proving: ClairveilProving): ClairveilWallet {
        require(network.chainId == deployment.privacyChainId)
        return ClairveilWallet(
            network,
            queries,
            material,
            storage,
            proving,
            ClairveilEvmAddressCodec::evmAddressBytes,
            { ClairveilEvmAddressCodec.evmAddressBytes(signer.address()) },
            { snapshots -> EvmV2Submitter(deployment, rpc, signer, abi, queries, snapshots).walletSubmitter() }
        )
    }
}
