package io.clairveil.cosmos.signing

public interface CosmosClairveilSigner {
    public suspend fun signDirect(signDocBytes: ByteArray): ByteArray
    public suspend fun publicKey(): ByteArray
    public suspend fun address(prefix: String): String
}
