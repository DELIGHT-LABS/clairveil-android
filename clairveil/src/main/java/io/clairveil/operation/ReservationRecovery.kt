package io.clairveil.operation

import io.clairveil.core.transaction.MinedRevertEvidence
import io.clairveil.reservation.ClairveilNoteReservationStore
import io.clairveil.reservation.releaseRevertedOperation
import io.clairveil.storage.NoteSpendState

/** Reconcile one complete direct submission using this reader's height-pinned nullifier evidence and the account's store. */
public suspend fun PrivacyBalanceSnapshot.releaseRevertedInputs(
    store: ClairveilNoteReservationStore,
    operationId: String,
    revert: MinedRevertEvidence
): Boolean {
    if (runtime.trust.chainId != revert.chainId || stateHeight < revert.height) return false
    val unspent = notes.filter { it.chainId == revert.chainId && it.state == NoteSpendState.VERIFIED_UNSPENT }
        .mapNotNull { it.nullifier?.let { nf -> "nullifier:" + nf.toHex() } }.toSet()
    return releaseRevertedOperation(store, operationId, revert, stateHeight, unspent)
}
