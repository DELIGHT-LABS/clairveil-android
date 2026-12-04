package io.clairveil.storage

import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.query.NullifierUsage
import io.clairveil.core.types.Bytes32

public object NoteMergeHelper {
    public fun merge(existing: List<StoredNote>, incoming: List<StoredNote>): List<StoredNote> {
        val byCommitment = LinkedHashMap<Bytes32, StoredNote>()
        existing.forEach { byCommitment[it.commitment] = it }
        incoming.forEach { note ->
            val old = byCommitment[note.commitment]
            byCommitment[note.commitment] = if (old == null) {
                note
            } else {
                require(old.chainId == note.chainId && old.format == note.format) { "Cannot merge note namespaces or payload versions" }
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
            incoming == NoteSpendState.UNKNOWN -> NoteSpendState.UNKNOWN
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
            height != null && height <= heightOrBlock
        }.map { note ->
            if (note.state == NoteSpendState.SPENT && note.spentAtHeightOrBlock?.let { it <= heightOrBlock } == true) {
                note.copy(merklePath = null)
            } else {
                note.copy(state = NoteSpendState.UNVERIFIED, spentAtHeightOrBlock = null, merklePath = null)
            }
        }
    }
}
