package io.clairveil.evm.address

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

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
