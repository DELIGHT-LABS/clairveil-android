package io.clairveil.wallet

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.merkle.TreeState
import io.clairveil.core.query.CommitmentPathsAtRoot
import io.clairveil.core.query.PrivacyBlockSource
import io.clairveil.core.runtime.AuditConfigurationV2
import io.clairveil.core.runtime.AuditKeyQueryV2
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.support.RealWalletFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HelperChainEvidenceTest {
    @Test fun aHigherTipMustStillContainTheProjectionBlock(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            val observed = h.wallet.runtime()
            val futureTip = PrivacyBlockId(h.r.chain, 21, Bytes32.from(ByteArray(32) { 5 }))
            var reportedTip = futureTip
            val api = object : ClairveilPrivacyReadApi by h.api, PrivacyBlockSource {
                override suspend fun blockId(height: Long?): PrivacyBlockId? =
                    if (height == futureTip.height) reportedTip else (h.api as PrivacyBlockSource).blockId(height)
            }
            val evidence = HelperChainEvidence.bind(api, observed, 19, h.effects)
            val config = h.api.getAuditConfigurationV2(20)
            val schedule = h.api.getAuditKeyScheduleV2(20)
            val key = h.api.getAuditKeyV2(schedule.activeEpoch, 20)
            val next = V2RuntimeSnapshot.verify(
                h.r.trust,
                h.r.chain,
                AuditConfigurationV2(config.networkNonce, config.initialHeight, config.circuitIdentity, 21),
                schedule.copy(stateHeight = 21),
                AuditKeyQueryV2(key.record, key.storeKey, 21),
                h.api.getCircuitConfig(),
                h.api.getDisclosureConfig()
            ).atBlock(futureTip)
            evidence.verify(next)
            reportedTip = futureTip.copy(hash = Bytes32.from(ByteArray(32) { 6 }))
            assertThrows(IllegalStateException::class.java) { runBlocking { evidence.verify(next) } }
            reportedTip = futureTip
            h.fork++
            assertThrows(IllegalStateException::class.java) { runBlocking { evidence.verify(next) } }
        }
    }

    @Test fun withoutBlockHashesReceiptMembershipAndSpentInputsRemainMandatory(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.TRANSFER).use { f ->
            val h = HelperWithdrawalFixture(f)
            val runtime = h.reopen(f.api).runtime()
            val effects = ClairveilHelperEffects(h.scope, h.asset, h.effects.inputs, f.inputs.map { it.commitment })
            h.r.spent = effects.inputs.map { it.toHex() }.toSet()
            var changedRoot = false
            var corruptSiblings = false
            val other = Bytes32.from(ByteArray(32) { 5 })
            val api = object : ClairveilPrivacyReadApi by f.api {
                override suspend fun getTreeStateAtHeight(stateHeight: Long): TreeState =
                    f.api.getTreeStateAtHeight(stateHeight).let { if (changedRoot) it.copy(root = other) else it }
                override suspend fun getCommitmentPathsAtRoot(commitments: List<Bytes32>, root: Bytes32, snapshotHeight: Long, stateHeight: Long?): CommitmentPathsAtRoot =
                    f.api.getCommitmentPathsAtRoot(commitments, root, snapshotHeight, stateHeight).let { response ->
                        if (!corruptSiblings) response else response.copy(paths = response.paths.map { it.copy(siblings = List(32) { other }) })
                    }
            }
            val evidence = HelperChainEvidence.bind(api, runtime, 20, effects)
            evidence.verify(runtime)
            assertEquals(20L, f.queriedPathStateHeight)
            h.r.spent = emptySet()
            assertThrows(IllegalStateException::class.java) { runBlocking { evidence.verify(runtime) } }
            h.r.spent = effects.inputs.map { it.toHex() }.toSet()
            changedRoot = true
            assertThrows(IllegalStateException::class.java) { runBlocking { evidence.verify(runtime) } }
            changedRoot = false
            corruptSiblings = true
            assertThrows(IllegalArgumentException::class.java) { runBlocking { HelperChainEvidence.bind(api, runtime, 20, effects) } }
        }
    }
}
