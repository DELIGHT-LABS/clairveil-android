package io.clairveil.prover.v2

import io.clairveil.core.types.Bytes32

/** Privacy EdDSA owner signature over the final audit intent, not an EVM/Cosmos transaction signature. */
public fun interface AuditOwnerSigner {
    public suspend fun sign(intent: Bytes32): ByteArray
}
