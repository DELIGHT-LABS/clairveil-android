package io.clairveil.cosmos.signing

import io.clairveil.cosmos.transaction.CosmosUnsignedTx

public data class CosmosSignRequest(
    public val signDocBytes: ByteArray,
    public val unsignedTx: CosmosUnsignedTx,
    public val bodyBytes: ByteArray = ByteArray(0),
    public val authInfoBytes: ByteArray = ByteArray(0)
)
