package io.clairveil.core.query

import io.clairveil.core.types.Bytes32

public data class NullifierStatus(
    public val nullifier: Bytes32,
    public val usage: NullifierUsage
) {
    public val used: Boolean
        get() = usage == NullifierUsage.SPENT

    public val verifiedUnspent: Boolean
        get() = usage == NullifierUsage.VERIFIED_UNSPENT

    public companion object {
        public fun spent(nullifier: Bytes32): NullifierStatus =
            NullifierStatus(nullifier = nullifier, usage = NullifierUsage.SPENT)

        public fun verifiedUnspent(nullifier: Bytes32): NullifierStatus =
            NullifierStatus(nullifier = nullifier, usage = NullifierUsage.VERIFIED_UNSPENT)

        public fun unknown(nullifier: Bytes32): NullifierStatus =
            NullifierStatus(nullifier = nullifier, usage = NullifierUsage.UNKNOWN)

        public fun fromUsed(nullifier: Bytes32, used: Boolean): NullifierStatus =
            if (used) spent(nullifier) else verifiedUnspent(nullifier)
    }
}
