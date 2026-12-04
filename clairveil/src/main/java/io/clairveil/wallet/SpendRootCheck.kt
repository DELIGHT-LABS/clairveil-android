package io.clairveil.wallet

import io.clairveil.core.note.SpendableNote
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.query.ClairveilPrivacyReadApi

/** Retains only path evidence, never the input plaintext. A newer tip can still recognize this root. */
internal class SpendRootCheck(inputs: List<SpendableNote>) {
    private val paths = inputs.associate { input ->
        input.commitment to input.merklePath.let { it.copy(siblings = it.siblings.toList(), pathHelper = it.pathHelper.toList()) }
    }

    private var verifiedBlock: PrivacyBlockId? = null

    suspend fun verify(api: ClairveilPrivacyReadApi, snapshot: AuditProofSnapshot) {
        val block = snapshot.runtime.block
        if (block != null && block == verifiedBlock) return
        val height = snapshot.runtime.stateHeight
        val root = paths.values.first().root
        val response = api.getCommitmentPathsAtRoot(paths.keys.toList(), root, stateHeight = height)
        require(response.root == root && response.snapshotHeight in 0..height && response.paths.size == paths.size)
        require(response.paths.map { it.commitment }.toSet() == paths.keys)
        response.paths.forEach { actual ->
            val expected = paths.getValue(actual.commitment)
            require(actual.leafIndex in 0 until response.leafCount && actual.leafIndex == expected.leafIndex && actual.siblings == expected.siblings)
            require(actual.pathHelper == List(32) { ((actual.leafIndex ushr it) and 1L).toInt() }) { "Spend path is no longer valid at this root" }
        }
        verifiedBlock = block
    }
}
