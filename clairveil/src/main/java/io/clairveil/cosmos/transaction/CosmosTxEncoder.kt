package io.clairveil.cosmos.transaction

import io.clairveil.cosmos.signing.CosmosSignRequest
import io.clairveil.cosmos.signing.CosmosSignedTx

public interface CosmosTxEncoder {
    public fun buildSignRequest(unsignedTx: CosmosUnsignedTx, publicKey: ByteArray, chainId: String): CosmosSignRequest
    public fun buildSignedTx(signRequest: CosmosSignRequest, signature: ByteArray): CosmosSignedTx
}
