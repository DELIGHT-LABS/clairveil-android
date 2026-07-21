package io.clairveil.storage

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilNoteCodec
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NoteSource
import io.clairveil.core.NullifierStatus
import io.clairveil.core.NullifierUsage
import io.clairveil.core.PrivacyScanCursorV1
import io.clairveil.core.ScanCursor
import io.clairveil.core.toLegacyScanCursor
import io.clairveil.core.toPrivacyScanCursorV1

public enum class NoteSpendState {
    UNVERIFIED,
    VERIFIED_UNSPENT,
    SPENT,
    UNKNOWN
}

public data class StoredNote(
    public val chainId: String,
    public val commitment: Bytes32,
    public val note: ClairveilNote,
    public val state: NoteSpendState = NoteSpendState.UNVERIFIED,
    public val merklePath: MerklePath? = null,
    public val nullifier: Bytes32? = null,
    public val source: NoteSource? = note.source,
    public val spentAtHeightOrBlock: Long? = null
) {
    init {
        require(chainId.isNotBlank()) { "chainId must not be blank" }
    }
}

public interface ClairveilNoteStore {
    public suspend fun upsert(notes: List<StoredNote>)
    public suspend fun markSpent(nullifiers: List<Bytes32>)
    public suspend fun setNullifierStatuses(statuses: List<NullifierStatus>) {
        markSpent(statuses.filter { it.used }.map { it.nullifier })
    }
    public suspend fun listTracked(assetId: AssetId? = null): List<StoredNote> =
        assetId?.let { listSpendable(it) } ?: emptyList()
    public suspend fun listSpendable(assetId: AssetId): List<StoredNote>
    public suspend fun getCursor(chainId: String): ScanCursor?
    public suspend fun setCursor(chainId: String, cursor: ScanCursor)
    public suspend fun getPrivacyScanCursor(chainId: String): PrivacyScanCursorV1? =
        getCursor(chainId)?.toPrivacyScanCursorV1()
    public suspend fun setPrivacyScanCursor(chainId: String, cursor: PrivacyScanCursorV1) {
        setCursor(chainId, cursor.toLegacyScanCursor())
    }
    public suspend fun rollbackTo(heightOrBlock: Long)
}

public object StoredNoteSerializer {
    public fun serializeNote(note: ClairveilNote): String = Hex.encode(ClairveilNoteCodec.encode(note))

    public fun deserializeNote(encoded: String): ClairveilNote = ClairveilNoteCodec.decode(Hex.decode(encoded))
}

public object NoteMergeHelper {
    public fun merge(existing: List<StoredNote>, incoming: List<StoredNote>): List<StoredNote> {
        val byCommitment = LinkedHashMap<Bytes32, StoredNote>()
        existing.forEach { byCommitment[it.commitment] = it }
        incoming.forEach { note ->
            val old = byCommitment[note.commitment]
            byCommitment[note.commitment] = if (old == null) {
                note
            } else {
                note.copy(
                    state = mergeState(old.state, note.state),
                    spentAtHeightOrBlock = old.spentAtHeightOrBlock ?: note.spentAtHeightOrBlock,
                    merklePath = note.merklePath ?: old.merklePath,
                    nullifier = note.nullifier ?: old.nullifier
                )
            }
        }
        return byCommitment.values.toList()
    }

    private fun mergeState(old: NoteSpendState, incoming: NoteSpendState): NoteSpendState =
        when {
            old == NoteSpendState.SPENT || incoming == NoteSpendState.SPENT -> NoteSpendState.SPENT
            old == NoteSpendState.VERIFIED_UNSPENT || incoming == NoteSpendState.VERIFIED_UNSPENT -> {
                NoteSpendState.VERIFIED_UNSPENT
            }
            old == NoteSpendState.UNKNOWN || incoming == NoteSpendState.UNKNOWN -> NoteSpendState.UNKNOWN
            else -> NoteSpendState.UNVERIFIED
        }

    public fun markSpent(notes: List<StoredNote>, nullifiers: List<Bytes32>): List<StoredNote> {
        if (nullifiers.isEmpty()) return notes
        val spent = nullifiers.toSet()
        return notes.map { note ->
            if (note.nullifier != null && note.nullifier in spent) {
                note.copy(state = NoteSpendState.SPENT)
            } else {
                note
            }
        }
    }

    public fun setNullifierStatuses(notes: List<StoredNote>, statuses: List<NullifierStatus>): List<StoredNote> {
        if (statuses.isEmpty()) return notes
        val byNullifier = statuses.associateBy { it.nullifier }
        return notes.map { note ->
            val status = note.nullifier?.let(byNullifier::get) ?: return@map note
            val nextState = when (status.usage) {
                NullifierUsage.SPENT -> NoteSpendState.SPENT
                NullifierUsage.VERIFIED_UNSPENT -> {
                    if (note.state == NoteSpendState.SPENT) NoteSpendState.SPENT else NoteSpendState.VERIFIED_UNSPENT
                }
                NullifierUsage.UNKNOWN -> {
                    if (note.state == NoteSpendState.SPENT) NoteSpendState.SPENT else NoteSpendState.UNKNOWN
                }
            }
            note.copy(state = nextState)
        }
    }

    public fun rollback(notes: List<StoredNote>, heightOrBlock: Long): List<StoredNote> {
        return notes.filter { note ->
            val height = note.source?.height
            height == null || height <= heightOrBlock
        }
    }
}

public class InMemoryClairveilNoteStore : ClairveilNoteStore {
    private val notesByCommitment = LinkedHashMap<Bytes32, StoredNote>()
    private val cursorsByChain = LinkedHashMap<String, ScanCursor>()
    private val privacyScanCursorsByChain = LinkedHashMap<String, PrivacyScanCursorV1>()

    override suspend fun upsert(notes: List<StoredNote>) {
        synchronized(this) {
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
                .filter { assetId == null || it.note.assetId == assetId }
                .sortedBy { it.note.amount.value }
        }
    }

    override suspend fun listSpendable(assetId: AssetId): List<StoredNote> {
        return synchronized(this) {
            notesByCommitment.values
                .filter { it.note.assetId == assetId && it.state == NoteSpendState.VERIFIED_UNSPENT }
                .sortedBy { it.note.amount.value }
        }
    }

    override suspend fun getCursor(chainId: String): ScanCursor? {
        return synchronized(this) { cursorsByChain[chainId] }
    }

    override suspend fun setCursor(chainId: String, cursor: ScanCursor) {
        synchronized(this) {
            cursorsByChain[chainId] = cursor
        }
    }

    override suspend fun getPrivacyScanCursor(chainId: String): PrivacyScanCursorV1? {
        return synchronized(this) { privacyScanCursorsByChain[chainId] }
    }

    override suspend fun setPrivacyScanCursor(chainId: String, cursor: PrivacyScanCursorV1) {
        synchronized(this) {
            privacyScanCursorsByChain[chainId] = cursor
        }
    }

    override suspend fun rollbackTo(heightOrBlock: Long) {
        synchronized(this) {
            NoteMergeHelper.rollback(notesByCommitment.values.toList(), heightOrBlock)
                .also {
                    notesByCommitment.clear()
                    it.forEach { note -> notesByCommitment[note.commitment] = note }
                }
            cursorsByChain.entries.removeIf { it.value.heightOrBlock > heightOrBlock }
            privacyScanCursorsByChain.entries.removeIf { it.value.height > heightOrBlock }
        }
    }

    public suspend fun totalSpendable(assetId: AssetId): BaseUnits {
        return listSpendable(assetId).fold(BaseUnits.ZERO) { acc, note -> acc + note.note.amount }
    }
}
