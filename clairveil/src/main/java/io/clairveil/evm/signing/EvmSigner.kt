package io.clairveil.evm.signing

import io.clairveil.evm.rpc.EvmCall

public interface EvmSigner {
    public suspend fun chainId(): Long
    public suspend fun address(): String
    public suspend fun signTransaction(call: EvmCall): ByteArray
}
