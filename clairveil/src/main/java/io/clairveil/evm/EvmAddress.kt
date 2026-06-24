package io.clairveil.evm

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException

private const val EVM_ADDRESS_SIZE = 20

internal fun ByteArray.asEvmAddressBytes(fieldName: String): ByteArray {
    if (size != EVM_ADDRESS_SIZE) {
        throw ClairveilException(
            ClairveilErrorCode.INVALID_ADDRESS,
            "EVM $fieldName must be 20 bytes, got $size bytes"
        )
    }
    return copyOf()
}
