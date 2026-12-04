package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.types.Bytes32
import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote

/** Checks inclusion effects against an already verified wallet read. Does not verify receipts or authorize spending. */
public object ClairveilReceiptProjection {
    /** Index an SDK wallet snapshot once, then compare each pending receipt using its own authenticated scope and asset. */
    public fun walletView(snapshot: PrivacyBalanceSnapshot): WalletView<Bytes32, Pair<PrivacyNoteScope, AssetId>> =
        WalletView(
            snapshot.projectionScope?.let { it to snapshot.asset },
            snapshot.stateHeight,
            snapshot.availableNotes?.asSequence()?.map(StoredNote::projectionNote)?.asIterable(),
            snapshot.notes.asSequence().map(StoredNote::projectionNote).asIterable()
        )

    /** Minimal evidence from a tracked note in a verified view. [originHeight] is its creation height. */
    public data class Note<Id : Any>(
        public val commitment: Id,
        public val nullifier: Id?,
        public val state: NoteSpendState,
        public val originHeight: Long?
    ) {
        override fun toString(): String = "ClairveilReceiptProjection.Note(<redacted>)"
    }

    /**
     * Bridge for a host's existing verified wallet view. [scope] must identify the network,
     * wallet/account, and asset of this view, independently of the receipt being compared.
     * Use canonical keys of the same type for both sides; this class does not parse them.
     * [available] is null for an incomplete view (an empty verified list is valid). It is a
     * subset of unspent notes: a reserved or already-spent owned output can still be observed.
     * [spentNullifiers] can supply verified spends even when their notes are no longer tracked.
     */
    public class WalletView<Id : Any, Scope : Any>(
        private val scope: Scope?,
        private val verifiedHeight: Long?,
        available: Iterable<Note<Id>>?,
        tracked: Iterable<Note<Id>>,
        spentNullifiers: Set<Id> = emptySet()
    ) {
        private val evidence = if (scope != null && verifiedHeight != null && verifiedHeight > 0 && available != null) {
            index(tracked, available, spentNullifiers)
        } else {
            null
        }

        /**
         * Use the inclusion height and exact effects of one verified transaction. Include only
         * outputs owned by this wallet. Their origin height must agree with the receipt; the
         * privacy index and the receipt need not use the same transaction hash.
         */
        public fun isReflected(scope: Scope, receiptHeight: Long?, spentInputs: Set<Id>, ownedOutputs: Set<Id>): Boolean {
            val height = receiptHeight ?: return false
            if (scope != this.scope || verifiedHeight == null || height <= 0 || verifiedHeight < height) return false
            val index = evidence ?: return false
            return spentInputs.all { it in index.spent && it !in index.conflictingNullifiers } &&
                ownedOutputs.all { index.origins[it] == height && it !in index.conflictingCommitments }
        }

        override fun toString(): String = "ClairveilReceiptProjection.WalletView(<redacted>)"
    }

    private class Evidence<Id : Any>(
        val spent: Set<Id>,
        val origins: Map<Id, Long>,
        val conflictingNullifiers: Set<Id>,
        val conflictingCommitments: Set<Id>
    )

    private fun <Id : Any> index(tracked: Iterable<Note<Id>>, available: Iterable<Note<Id>>, spentNullifiers: Set<Id>): Evidence<Id>? {
        val byCommitment = HashMap<Id, Note<Id>>()
        val byNullifier = HashMap<Id, Id>()
        val spent = HashSet(spentNullifiers)
        val origins = HashMap<Id, Long>()
        val conflictingNullifiers = HashSet<Id>()
        val conflictingCommitments = HashSet<Id>()
        for (note in tracked) {
            val (commitment, nullifier, state, originHeight) = note
            byCommitment.put(commitment, note)?.let { previous ->
                conflictingCommitments.add(commitment)
                previous.nullifier?.let(conflictingNullifiers::add)
                nullifier?.let(conflictingNullifiers::add)
            }
            if (nullifier == null) continue
            byNullifier.put(nullifier, commitment)?.let { previous ->
                conflictingNullifiers.add(nullifier)
                conflictingCommitments.add(previous)
                conflictingCommitments.add(commitment)
            }
            if (state == NoteSpendState.SPENT) {
                spent.add(nullifier)
            } else if (nullifier in spentNullifiers) {
                conflictingNullifiers.add(nullifier)
                conflictingCommitments.add(commitment)
            }
            if (originHeight != null && (state == NoteSpendState.SPENT || state == NoteSpendState.VERIFIED_UNSPENT)) {
                origins[commitment] = originHeight
            }
        }

        val availableCommitments = HashSet<Id>()
        val availableNullifiers = HashSet<Id>()
        for (note in available) {
            val (commitment, nullifier, state) = note
            if (state != NoteSpendState.VERIFIED_UNSPENT || nullifier == null || nullifier in spent) return null
            if (!availableCommitments.add(commitment) || !availableNullifiers.add(nullifier)) return null
            if (byCommitment[commitment] != note || byNullifier[nullifier] != commitment) return null
        }
        return Evidence(spent, origins, conflictingNullifiers, conflictingCommitments)
    }
}

private fun StoredNote.projectionNote(): ClairveilReceiptProjection.Note<Bytes32> =
    ClairveilReceiptProjection.Note(commitment, nullifier, state, source?.height)
