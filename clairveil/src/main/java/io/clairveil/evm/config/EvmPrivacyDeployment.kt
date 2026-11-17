package io.clairveil.evm.config

/** Operator-published deployment manifest trusted by the host, not inferred from an LCD response. */
public data class EvmPrivacyDeployment(
    public val evmChainId: Long,
    public val privacyChainId: String,
    public val address: String,
    public val abi: String,
    public val nativeAsset: io.clairveil.core.types.Bytes32
) {
    init {
        require(evmChainId > 0 && privacyChainId.isNotBlank() && address.matches(Regex("0x[0-9a-fA-F]{40}")) && abi.isNotBlank())
    }
}
