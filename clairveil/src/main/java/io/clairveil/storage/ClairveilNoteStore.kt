package io.clairveil.storage

import io.clairveil.core.asset.AssetId
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.types.Bytes32

public interface ClairveilNoteStore {
    /** Atomically claim an empty partition, or require that its persisted owner exactly matches. */
    public suspend fun bindScope(scope: PrivacyNoteScope)
    public suspend fun upsert(notes: List<StoredNote>)
    public suspend fun markSpent(nullifiers: List<Bytes32>)
    public suspend fun setNullifierStatuses(statuses: List<NullifierStatus>)
    public suspend fun listTracked(assetId: AssetId? = null): List<StoredNote>
    public suspend fun listSpendable(assetId: AssetId): List<StoredNote>
    public suspend fun getPrivacyScanCursor(chainId: String): PrivacyScanCursorV1? = readPrivacyScanCheckpoint(chainId).cursor

    /** Read both values from the same database snapshot. */
    public suspend fun readPrivacyScanCheckpoint(chainId: String): PrivacyScanCheckpoint

    public suspend fun commitScan(update: ClairveilNoteStoreScanCommit)
    public suspend fun rollbackTo(heightOrBlock: Long)
}
