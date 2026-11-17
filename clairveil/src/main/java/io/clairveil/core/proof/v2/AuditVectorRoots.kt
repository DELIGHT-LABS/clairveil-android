package io.clairveil.core.proof.v2

import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

internal object AuditVectorRoots {
    fun root(label: String, values: List<Bytes32>, capacity: Int): Bytes32 {
        if (values.isEmpty()) return Bytes32.from(ByteArray(32))
        require(capacity in listOf(1, 2, 16, 32) && values.size <= capacity)
        val leaf = GoClairveilCompat.domainFieldV1("clairveil.batch-vector.$label.leaf.v1")
        val node = GoClairveilCompat.domainFieldV1("clairveil.batch-vector.$label.node.v1")
        val root = GoClairveilCompat.domainFieldV1("clairveil.batch-vector.$label.root.v1")
        var layer = List(capacity) { index ->
            val enabled = index < values.size
            val value = if (enabled) V2Encoding.field(values[index].toByteArray(), true) else BigInteger.ZERO
            GoClairveilCompat.mimcHash(leaf, BigInteger.valueOf(index.toLong()), if (enabled) BigInteger.ONE else BigInteger.ZERO, value)
        }
        var level = 0L
        while (layer.size > 1) {
            layer = layer.chunked(2).map { GoClairveilCompat.mimcHash(node, BigInteger.valueOf(level), it[0], it[1]) }
            level++
        }
        return Bytes32.from(V2Encoding.field(GoClairveilCompat.mimcHash(root, BigInteger.valueOf(capacity.toLong()), BigInteger.valueOf(values.size.toLong()), layer.single())))
    }
}
