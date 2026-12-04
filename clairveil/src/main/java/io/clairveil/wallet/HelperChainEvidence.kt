package io.clairveil.wallet

import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.merkle.requireMembership
import io.clairveil.core.query.PrivacyBlockSource
import io.clairveil.core.query.requireCanonicalBlock
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.query.ClairveilPrivacyReadApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Only public chain evidence survives into proof/approval. Never retain the projected inventory there. */
internal class HelperChainEvidence(private val check: suspend (V2RuntimeSnapshot) -> Unit) {
    suspend fun verify(current: V2RuntimeSnapshot) = check(current)

    companion object {
        fun bindPoint(blocks: PrivacyBlockSource, at: V2RuntimeSnapshot, receipt: PrivacyBlockId): HelperChainEvidence {
            val observed = requireNotNull(at.block)
            require(receipt.chainId == observed.chainId && receipt.height <= observed.height)
            return bindPinned(blocks, at, listOf(receipt))
        }

        private fun bindPinned(blocks: PrivacyBlockSource, at: V2RuntimeSnapshot, historical: List<PrivacyBlockId>): HelperChainEvidence {
            val observed = requireNotNull(at.block)
            val trust = at.trust
            return HelperChainEvidence { current ->
                check(current.trust == trust && current.stateHeight >= observed.height) { "Follow-up proof is behind or outside the helper projection" }
                val tip = checkNotNull(current.block) { "Current block identity is unavailable" }
                check(tip.height != observed.height || tip == observed) { "Confirmed helper projection is no longer on this chain" }
                // A snapshot may have been cached before a spend read; never treat it as a fresh block lookup.
                coroutineScope {
                    val checks = (historical + observed + tip).distinct().map { anchor ->
                        async { check(blocks.blockId(anchor.height) == anchor) { "Confirmed helper projection is no longer on this chain" } }
                    }
                    checks.forEach { it.await() }
                }
            }
        }

        suspend fun bind(api: ClairveilPrivacyReadApi, at: V2RuntimeSnapshot, height: Long, effects: ClairveilHelperEffects): HelperChainEvidence {
            if (at.block != null) {
                val blocks = checkNotNull(api as? PrivacyBlockSource) { "Projection block identity is unavailable" }
                return bindPinned(blocks, at, emptyList())
            }

            // Without block hashes, pin membership and spend evidence at the receipt, never just its height.
            val tree = api.getTreeStateAtHeight(height)
            val outputs = effects.outputs
            val paths = api.getCommitmentPathsAtRoot(outputs, tree.root, stateHeight = height)
            require(paths.root == tree.root && paths.leafCount == tree.size && paths.snapshotHeight in 0..height)
            require(paths.paths.size == outputs.size && paths.paths.map { it.commitment }.toSet() == outputs.toSet())
            paths.paths.forEach {
                require(it.leafIndex in 0 until tree.size)
                MerklePath(tree.root, it.siblings, it.leafIndex, it.pathHelper).requireMembership(it.commitment, tree.root)
            }
            val trust = at.trust
            val observedHeight = at.stateHeight
            val inputs = effects.inputs
            return HelperChainEvidence { current ->
                check(current.trust == trust && current.stateHeight >= observedHeight) { "Follow-up proof is behind or outside the helper projection" }
                val currentTree = api.getTreeStateAtHeight(height)
                check(currentTree.root == tree.root && currentTree.size == tree.size) { "Helper receipt tree changed" }
                if (inputs.isNotEmpty()) {
                    val states = api.checkNullifiersAtHeight(inputs, height)
                    check(states.size == inputs.size && states.all { it.used } && states.map { it.nullifier }.toSet() == inputs.toSet()) { "Helper input consumption is no longer confirmed" }
                }
                api.requireCanonicalBlock(current.block, "Spend block changed during verification")
            }
        }
    }
}
