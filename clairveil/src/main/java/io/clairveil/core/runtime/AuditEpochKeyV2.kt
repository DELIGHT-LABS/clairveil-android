package io.clairveil.core.runtime

import io.clairveil.core.audit.v2.AuditKeyV2
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.types.Bytes32
import java.math.BigInteger
import java.nio.ByteBuffer

/** Public key record and verified PoP. PoP does not authenticate governance or the query provider. */
public class AuditEpochKeyV2 private constructor(
    public val epoch: BigInteger,
    public val key: AuditKeyV2,
    public val activationHeight: Long,
    public val registeredHeight: Long,
    public val originKind: Int,
    public val originAnchor: Bytes32
) {
    public companion object {
        public fun parse(record: ByteArray, network: Bytes32, initialHeight: Long): AuditEpochKeyV2 {
            require(record.size == 261 && initialHeight > 0)
            val buffer = ByteBuffer.wrap(record)
            fun bytes(n: Int): ByteArray = ByteArray(n).also { buffer.get(it) }
            fun unsigned(): BigInteger = BigInteger(1, bytes(8))
            fun height(): Long = unsigned().also { require(it.bitLength() <= 63) }.toLong()
            require(buffer.short.toInt() == 1) { "Invalid audit key record version" }
            val epoch = unsigned().also { require(it.signum() > 0) }
            val id = Bytes32.from(bytes(32))
            require(buffer.short.toInt() == 2) { "Invalid audit suite" }
            val key = AuditKeyV2.parse(bytes(64), id)
            val activation = height()
            val registered = height()
            val origin = buffer.get().toInt() and 255
            val anchor = Bytes32.from(bytes(32))
            val originHeight = height()
            require(origin in 1..3 && originHeight == registered)
            if (origin == 3) {
                require(epoch == BigInteger.ONE && activation == initialHeight - 1 && registered == initialHeight - 1)
            } else {
                require(activation > registered)
            }
            val encodedR = bytes(64)
            val pointR = AuditKeyV2.fromPoint64(encodedR).point
            val response = BigInteger(1, bytes(32))
            require(response < GoClairveilCompat.curveOrder)
            val epochBytes = ByteArray(8).also { epoch.toByteArray().takeLast(8).toByteArray().copyInto(it, 8 - minOf(8, epoch.toByteArray().size)) }
            val metadata = epochBytes + ByteBuffer.allocate(10).putLong(activation).putShort(2).array()
            val challenge = BigInteger(
                1,
                CryptoPrimitives.sha256(
                    "clairveil.audit.key-pop.v1".encodeToByteArray(),
                    network.toByteArray(),
                    metadata,
                    key.point64(),
                    encodedR
                )
            ).mod(GoClairveilCompat.curveOrder)
            val left = GoClairveilCompat.derivePublicKey(response)
            val product = GoClairveilCompat.scalarMultiply(EdwardsPoint(key.point.x, key.point.y), challenge)
            val right = GoClairveilCompat.addPoints(EdwardsPoint(pointR.x, pointR.y), product)
            require(left == right) { "Audit key possession proof mismatch" }
            return AuditEpochKeyV2(epoch, key, activation, registered, origin, anchor)
        }
    }
}
