package io.clairveil.storage

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.note.matchesAssetId
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanValidationStateSnapshotV2
import io.clairveil.core.scan.detached
import io.clairveil.core.types.Bytes32

public class InMemoryClairveilNoteStore : ClairveilNoteStore {
    private var owner: PrivacyNoteScope? = null

    override suspend fun bindScope(scope: PrivacyNoteScope) {
        synchronized(this) {
            require(owner == null || owner == scope) { "Note store belongs to another wallet, chain or pool" }
            require(owner != null || (notesByCommitment.isEmpty() && privacyScanCursorsByChain.isEmpty() && privacyScanValidationStatesByChain.isEmpty())) {
                "Cannot adopt an unscoped note inventory; migrate it to its verified owner or rescan"
            }
            owner = scope
        }
    }

    private val notesByCommitment = LinkedHashMap<Bytes32, StoredNote>()
    private val privacyScanCursorsByChain = LinkedHashMap<String, PrivacyScanCursorV1>()
    private val privacyScanValidationStatesByChain = LinkedHashMap<String, PrivacyScanValidationStateSnapshotV2>()

    override suspend fun upsert(notes: List<StoredNote>) {
        synchronized(this) {
            require(notes.all { owner == null || it.chainId == owner?.chainId }) { "Notes belong to another chain" }
            validatePartition(notes)
            NoteMergeHelper.merge(notesByCommitment.values.toList(), notes)
                .also {
                    notesByCommitment.clear()
                    it.forEach { note -> notesByCommitment[note.commitment] = note }
                }
        }
    }

    override suspend fun markSpent(nullifiers: List<Bytes32>) {
        synchronized(this) {
            NoteMergeHelper.markSpent(notesByCommitment.values.toList(), nullifiers)
                .also {
                    notesByCommitment.clear()
                    it.forEach { note -> notesByCommitment[note.commitment] = note }
                }
        }
    }

    override suspend fun setNullifierStatuses(statuses: List<NullifierStatus>) {
        synchronized(this) {
            NoteMergeHelper.setNullifierStatuses(notesByCommitment.values.toList(), statuses)
                .also {
                    notesByCommitment.clear()
                    it.forEach { note -> notesByCommitment[note.commitment] = note }
                }
        }
    }

    override suspend fun listTracked(assetId: AssetId?): List<StoredNote> {
        return synchronized(this) {
            notesByCommitment.values
                .filter { assetId == null || it.note.matchesAssetId(assetId) }
                .sortedBy { it.note.amount.value }
        }
    }

    override suspend fun listSpendable(assetId: AssetId): List<StoredNote> {
        return synchronized(this) {
            notesByCommitment.values
                .filter { it.note.matchesAssetId(assetId) && it.state == NoteSpendState.VERIFIED_UNSPENT && it.nullifier != null }
                .sortedBy { it.note.amount.value }
        }
    }

    override suspend fun getPrivacyScanCursor(chainId: String): PrivacyScanCursorV1? {
        return synchronized(this) { privacyScanCursorsByChain[chainId] }
    }

    override suspend fun readPrivacyScanCheckpoint(chainId: String): PrivacyScanCheckpoint = synchronized(this) {
        PrivacyScanCheckpoint(privacyScanCursorsByChain[chainId], privacyScanValidationStatesByChain[chainId]?.detached())
    }

    override suspend fun commitScan(update: ClairveilNoteStoreScanCommit) {
        synchronized(this) {
            require(owner == null || update.chainId == owner?.chainId) { "Scan belongs to another chain" }
            if (owner?.format == ClairveilNoteFormat.AUDIT_V2) require(update.scope == owner) { "V2 scan requires its exact persisted scope" }
            if (owner?.format == ClairveilNoteFormat.AUDIT_V2) {
                require((update.privacyScanCursor == null) == (update.privacyScanValidationState == null)) { "A V2 checkpoint must be complete" }
            }
            if (update.scope != null) require(update.scope == owner) { "Scan scope mismatch" }
            validatePartition(update.notes)
            check(update.privacyScanCursor == null || privacyScanCursorsByChain[update.chainId] == update.expectedPrivacyCursor) {
                "Privacy scan checkpoint changed; resume from the current store"
            }
            require(update.privacyScanCursor == null || update.expectedPrivacyCursor == null || !update.expectedPrivacyCursor.advancesFrom(update.privacyScanCursor)) { "Use explicit rollback to rewind a checkpoint" }
            val validation = update.privacyScanValidationState?.detached()
            val merged = NoteMergeHelper.merge(notesByCommitment.values.toList(), update.notes)
            val refreshed = NoteMergeHelper.setNullifierStatuses(merged, update.nullifierStatuses)
            val next = NoteMergeHelper.markSpent(refreshed, update.spentNullifiers).associateBy { it.commitment }
            notesByCommitment.clear()
            notesByCommitment.putAll(next)
            update.privacyScanCursor?.let { cursor -> privacyScanCursorsByChain[update.chainId] = cursor }
            validation?.let { state -> privacyScanValidationStatesByChain[update.chainId] = state }
        }
    }

    override suspend fun rollbackTo(heightOrBlock: Long) {
        require(heightOrBlock >= 0)
        synchronized(this) {
            NoteMergeHelper.rollback(notesByCommitment.values.toList(), heightOrBlock)
                .also {
                    notesByCommitment.clear()
                    it.forEach { note -> notesByCommitment[note.commitment] = note }
                }
            // No historical atomic checkpoint is retained by this in-memory implementation.
            privacyScanCursorsByChain.clear()
            privacyScanValidationStatesByChain.clear()
        }
    }

    public suspend fun totalSpendable(assetId: AssetId): BaseUnits {
        return listSpendable(assetId).fold(BaseUnits.ZERO) { acc, note -> acc + note.note.amount }
    }

    private fun validatePartition(notes: List<StoredNote>) {
        for (note in notes) {
            require(owner == null || note.format == owner?.format) { "Note payload version differs from the store" }
            if (note.format == ClairveilNoteFormat.AUDIT_V2) StoredNoteRecordCodec.validate(note, requireNotNull(owner) { "Bind a V2 store before writing" })
        }
    }
}
