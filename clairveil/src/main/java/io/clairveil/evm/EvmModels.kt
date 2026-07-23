package io.clairveil.evm

import io.clairveil.cosmos.ClairveilCosmosConfig

public data class ClairveilEvmPrecompileCapabilities(
    public val depositProofAbiEnabled: Boolean = false,
    public val transferEnabled: Boolean = true,
    public val withdrawEnabled: Boolean = true,
    public val relayedWithdrawEnabled: Boolean = true,
    public val batchTransferEnabled: Boolean = false,
    public val selfViewDisclosureEnabled: Boolean = false
)

public data class ClairveilEvmConfig(
    public val rpcUrl: String,
    public val restEndpoint: String,
    public val chainId: String,
    public val evmChainId: Long? = null,
    public val accountPrefix: String,
    public val requireDepositProof: Boolean = false,
    public val depositProofAbiEnabled: Boolean = false,
    public val transferProverAccountPrefix: String? = null,
    public val withdrawProverAccountPrefix: String? = null,
    public val shieldedAddressPrefix: String,
    public val denom: String,
    public val displayExponent: Int,
    public val privacyPrecompileAddress: String = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
    public val deploymentBlock: Long = 0L,
    public val scanBlockRange: Long = 9_999L,
    public val displayName: String? = null,
    public val requirePrivacyDeploymentSignal: Boolean = true,
    public val requirePrivacyReceiptVerification: Boolean = true,
    public val precompileCapabilities: ClairveilEvmPrecompileCapabilities = ClairveilEvmPrecompileCapabilities(
        depositProofAbiEnabled = depositProofAbiEnabled
    )
) {
    init {
        require(rpcUrl.isNotBlank()) { "rpcUrl must not be blank" }
        require(restEndpoint.isNotBlank()) { "restEndpoint must not be blank" }
        require(chainId.isNotBlank()) { "chainId must not be blank" }
        require(evmChainId == null || evmChainId > 0) { "evmChainId must be positive" }
        require(accountPrefix.isNotBlank()) { "accountPrefix must not be blank" }
        require(transferProverAccountPrefix == null || transferProverAccountPrefix.isNotBlank()) {
            "transferProverAccountPrefix must not be blank"
        }
        require(withdrawProverAccountPrefix == null || withdrawProverAccountPrefix.isNotBlank()) {
            "withdrawProverAccountPrefix must not be blank"
        }
        require(shieldedAddressPrefix.isNotBlank()) { "shieldedAddressPrefix must not be blank" }
        require(denom.isNotBlank()) { "denom must not be blank" }
        require(displayExponent >= 0) { "displayExponent must be non-negative" }
        require(privacyPrecompileAddress.isNotBlank()) { "privacyPrecompileAddress must not be blank" }
        require(deploymentBlock >= 0) { "deploymentBlock must be non-negative" }
        require(scanBlockRange > 0) { "scanBlockRange must be positive" }
        require(precompileCapabilities.depositProofAbiEnabled == depositProofAbiEnabled) {
            "precompileCapabilities.depositProofAbiEnabled must match depositProofAbiEnabled"
        }
    }

    public fun toCosmosQueryConfig(): ClairveilCosmosConfig = ClairveilCosmosConfig(
        restEndpoint = restEndpoint,
        chainId = chainId,
        accountPrefix = accountPrefix,
        shieldedAddressPrefix = shieldedAddressPrefix,
        denom = denom,
        displayExponent = displayExponent,
        requireDepositProof = requireDepositProof
    )
}

public data class EvmCall(
    public val to: String,
    public val valueWei: String = "0",
    public val data: ByteArray,
    public val gasLimit: Long? = null
)

public data class EvmLogRequest(
    public val fromBlock: Long,
    public val toBlock: Long? = null,
    public val address: String,
    public val topics: List<ByteArray?> = emptyList()
) {
    init {
        require(fromBlock >= 0) { "fromBlock must be non-negative" }
        require(toBlock == null || toBlock >= fromBlock) { "toBlock must be greater than or equal to fromBlock" }
        require(address.isNotBlank()) { "address must not be blank" }
    }
}
