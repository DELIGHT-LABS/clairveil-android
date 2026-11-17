package io.clairveil.query

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.query.AssetRegistryLookup
import io.clairveil.core.query.CircuitConfig
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.CommitmentInfo
import io.clairveil.core.query.CommitmentPathsAtRoot
import io.clairveil.core.query.DisclosureConfig
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.query.ReserveState
import io.clairveil.core.runtime.AuditConfigurationV2
import io.clairveil.core.runtime.AuditKeyQueryV2
import io.clairveil.core.runtime.AuditKeyScheduleV2
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanPageV2
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

public interface ClairveilPrivacyReadApi : ClairveilV2ReadQueries {
    public suspend fun getAuditConfigurationV2(stateHeight: Long? = null): AuditConfigurationV2 = unsupportedQuery("audit_configuration_v2")
    public suspend fun getAuditKeyScheduleV2(stateHeight: Long? = null): AuditKeyScheduleV2 = unsupportedQuery("audit_key_schedule_v2")
    public suspend fun getAuditKeyV2(epoch: BigInteger, stateHeight: Long? = null): AuditKeyQueryV2 = unsupportedQuery("audit_key_v2")
    override suspend fun getPrivacyScanAtHeight(cursor: PrivacyScanCursorV1, stateHeight: Long): PrivacyScanPageV2 = unsupportedQuery("privacy_scan_at_height")
    override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> = unsupportedQuery("nullifiers_at_height")
    public suspend fun getChainReport(): PrivacyChainReport
    public suspend fun getObservedChainId(): String? = getChainReport().observedChainId
    public suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo =
        unsupportedQuery("commitment")
    public suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> =
        unsupportedQuery("nullifiers")
    public suspend fun getMerklePath(commitment: Bytes32): MerklePath
    public suspend fun getTreeStateAtHeight(stateHeight: Long): io.clairveil.core.merkle.TreeState = unsupportedQuery("tree_state_at_height")
    public suspend fun getDisclosureConfig(): DisclosureConfig =
        unsupportedQuery("disclosure_config")
    public suspend fun getCircuitConfig(): CircuitConfig =
        unsupportedQuery("circuit_config")
    public suspend fun getReserve(denom: String): ReserveState =
        unsupportedQuery("reserve")
    public suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup =
        unsupportedQuery("asset_by_denom")
    public suspend fun getAssetById(assetId: Bytes32): AssetRegistryLookup =
        unsupportedQuery("asset_by_id")

    /** snapshotHeight pins the root's creation metadata (0 resolves it); stateHeight pins the query store. */
    public suspend fun getCommitmentPathsAtRoot(
        commitments: List<Bytes32>,
        root: Bytes32,
        snapshotHeight: Long = 0,
        stateHeight: Long? = null
    ): CommitmentPathsAtRoot =
        unsupportedQuery("commitment_paths_at_root")
    public suspend fun getPrivacyScan(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 =
        unsupportedQuery("privacy_scan")

    private fun unsupportedQuery(name: String): Nothing =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "Privacy query is not implemented: $name")
}
