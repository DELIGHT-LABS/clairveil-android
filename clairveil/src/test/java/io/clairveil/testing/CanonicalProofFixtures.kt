package io.clairveil.testing

import io.clairveil.core.Hex

internal fun canonicalDepositProofBytes(): ByteArray = ByteArray(164).apply {
    this[0] = 0x40
    this[32] = 0x40
    this[96] = 0x40
    this[132] = 0x40
}

internal fun canonicalNonzeroDepositProofBytes(): ByteArray = Hex.decode(
    "8000000000000000000000000000000000000000000000000000000000000001" +
        "998e9393920d483a7260bfb731fb5d25f1aa493335a9e71297e485b7aef312c2" +
        "1800deef121f1e76426a00665e5c4479674322d4f75edadd46debd5cd992f6ed" +
        "8000000000000000000000000000000000000000000000000000000000000001" +
        "00000000" +
        "8000000000000000000000000000000000000000000000000000000000000001"
)
