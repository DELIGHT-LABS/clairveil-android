package io.clairveil.core.proof.v2

import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.types.Bytes32

/** Artifact hash must be the SHA-256 of a locally validated exact manifest, not an arbitrary label. */
public class AuditProofSnapshot(public val runtime: V2RuntimeSnapshot, public val artifactHash: Bytes32) {
    init { require(artifactHash != Bytes32.from(ByteArray(32))) }
    public fun sameNamespace(other: AuditProofSnapshot): Boolean = runtime.networkDigest == other.runtime.networkDigest &&
        runtime.auditKey.epoch == other.runtime.auditKey.epoch && runtime.auditKey.key.keyId == other.runtime.auditKey.key.keyId &&
        runtime.trust.circuitIdentity == other.runtime.trust.circuitIdentity && artifactHash == other.artifactHash
}
