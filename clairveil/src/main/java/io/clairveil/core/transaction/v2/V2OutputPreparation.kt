package io.clairveil.core.transaction.v2

import io.clairveil.core.types.Bytes32

/** Trusted-wallet output preparation. Persist only [effect], never the private blindings. */
public class V2OutputPreparation internal constructor(
    public val effect: V2OutputEffect,
    userBlinding: Bytes32,
    fullBlinding: Bytes32
) : AutoCloseable {
    private val user = userBlinding.toByteArray()
    private val full = fullBlinding.toByteArray()
    private var closed = false
    public fun exportDisclosureBlindings(): Pair<Bytes32, Bytes32> {
        check(!closed) { "Output preparation was cleared" }
        return Bytes32.from(user) to Bytes32.from(full)
    }
    override fun close() {
        user.fill(0)
        full.fill(0)
        closed = true
    }
    override fun toString(): String = "V2OutputPreparation(<redacted>)"
}
