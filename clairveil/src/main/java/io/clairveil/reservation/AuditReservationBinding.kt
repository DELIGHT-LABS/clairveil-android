package io.clairveil.reservation

import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

/** Public V2 reservation namespace. Never persist audit randomness or a full witness in metadata. */
public data class AuditReservationBinding(
    public val networkId: Bytes32,
    public val keyId: Bytes32,
    public val epoch: BigInteger,
    public val artifactHash: Bytes32,
    public val expiresAtUnix: Long
) {
    init {
        val zero = Bytes32.from(ByteArray(32))
        require(networkId != zero && keyId != zero && artifactHash != zero)
        require(epoch.signum() > 0 && epoch.bitLength() <= 64 && expiresAtUnix > 0)
    }

    public fun validFor(snapshot: AuditProofSnapshot, nowUnix: Long): Boolean =
        nowUnix >= 0 && nowUnix < expiresAtUnix && !snapshot.runtime.schedule.halted &&
            networkId == snapshot.runtime.networkDigest && keyId == snapshot.runtime.auditKey.key.keyId &&
            epoch == snapshot.runtime.auditKey.epoch && artifactHash == snapshot.artifactHash

    public fun metadata(): Map<String, String> = mapOf(
        "audit_network_id" to networkId.toHex(),
        "audit_key_id" to keyId.toHex(),
        "audit_epoch" to epoch.toString(),
        "audit_artifact_hash" to artifactHash.toHex(),
        "audit_expires_at_unix" to expiresAtUnix.toString()
    )

    public companion object {
        public fun fromMetadata(metadata: Map<String, String>): AuditReservationBinding {
            fun digest(name: String): Bytes32 {
                val value = requireNotNull(metadata[name]) { "Missing audit reservation field $name" }
                require(value.matches(Regex("[0-9a-f]{64}")))
                return Bytes32.fromHex(value)
            }
            fun decimal(name: String): BigInteger {
                val value = requireNotNull(metadata[name]) { "Missing audit reservation field $name" }
                require(value.matches(Regex("[1-9][0-9]*")) && value.length <= 20)
                return BigInteger(value)
            }
            val expiry = decimal("audit_expires_at_unix")
            require(expiry.bitLength() <= 63)
            return AuditReservationBinding(
                digest("audit_network_id"),
                digest("audit_key_id"),
                decimal("audit_epoch"),
                digest("audit_artifact_hash"),
                expiry.toLong()
            )
        }

        public fun from(snapshot: AuditProofSnapshot, expiresAtUnix: Long): AuditReservationBinding = AuditReservationBinding(
            snapshot.runtime.networkDigest,
            snapshot.runtime.auditKey.key.keyId,
            snapshot.runtime.auditKey.epoch,
            snapshot.artifactHash,
            expiresAtUnix
        )
    }
}
