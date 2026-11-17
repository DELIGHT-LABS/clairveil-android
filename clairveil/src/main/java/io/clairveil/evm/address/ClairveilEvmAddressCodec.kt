package io.clairveil.evm.address

import io.clairveil.core.encoding.Hex

public object ClairveilEvmAddressCodec {
    public fun evmAddressBytes(address: String): ByteArray =
        Hex.decode(address).asEvmAddressBytes("EVM address")
}
