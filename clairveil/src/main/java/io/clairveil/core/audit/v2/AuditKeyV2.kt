package io.clairveil.core.audit.v2

import io.clairveil.core.account.ShieldedPublicKey
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32

/** Validated nonidentity prime-subgroup public key and its deterministic Suite 2 identity. */
public class AuditKeyV2 private constructor(
    public val point: ShieldedPublicKey,
    public val keyId: Bytes32
) {
    public fun point64(): ByteArray = V2Encoding.field(point.x) + V2Encoding.field(point.y)
    public companion object {
        public fun fromPoint64(bytes: ByteArray): AuditKeyV2 {
            require(bytes.size == 64) { "Audit public point must be 64 bytes" }
            val point = V2Encoding.point(V2Encoding.field(bytes.copyOf(32)), V2Encoding.field(bytes.copyOfRange(32, 64)))
            val id = CryptoPrimitives.sha256("clairveil.audit.key.v1".encodeToByteArray(), byteArrayOf(0, 2), bytes)
            return AuditKeyV2(point, Bytes32.from(id))
        }
        public fun parse(bytes: ByteArray, expectedId: Bytes32): AuditKeyV2 = fromPoint64(bytes).also {
            require(it.keyId == expectedId) { "Audit key identity mismatch" }
        }
    }
}
