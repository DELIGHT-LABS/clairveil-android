package io.clairveil.core.runtime

import io.clairveil.core.types.Bytes32

/** Committed block identity reported by the configured operator; not a light-client proof. */
public data class PrivacyBlockId(val chainId: String, val height: Long, val hash: Bytes32) {
    init { require(chainId.isNotBlank() && height > 0 && hash != Bytes32.from(ByteArray(32))) }
}
