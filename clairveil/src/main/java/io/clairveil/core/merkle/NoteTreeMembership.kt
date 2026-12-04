package io.clairveil.core.merkle

import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

internal fun MerklePath.indexBits(): List<Int> {
    require(leafIndex in 0..0xffffffffL && siblings.size == 32)
    val bits = List(32) { ((leafIndex ushr it) and 1).toInt() }
    require(pathHelper.isEmpty() || pathHelper == bits) { "Merkle path helper/index mismatch" }
    return bits
}

internal fun MerklePath.requireMembership(commitment: Bytes32, expected: Bytes32) {
    require(root == expected)
    val bits = indexBits()
    val domain = GoClairveilCompat.domainFieldV1("clairveil.note-tree-node.v1")
    var value = V2Encoding.field(commitment.toByteArray())
    siblings.forEachIndexed { i, raw ->
        val sibling = V2Encoding.field(raw.toByteArray())
        value = GoClairveilCompat.mimcHash(domain, BigInteger.valueOf(i.toLong()), if (bits[i] == 0) value else sibling, if (bits[i] == 0) sibling else value)
    }
    require(V2Encoding.field(value).contentEquals(expected.toByteArray())) { "Merkle path does not match the prepared root" }
}
