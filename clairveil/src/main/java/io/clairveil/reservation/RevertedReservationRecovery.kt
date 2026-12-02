package io.clairveil.reservation

import io.clairveil.core.transaction.MinedRevertEvidence

internal suspend fun releaseRevertedOperation(
    store: ClairveilNoteReservationStore,
    operationId: String,
    revert: MinedRevertEvidence,
    checkedHeight: Long,
    unspent: Set<String>
): Boolean {
    if (operationId.isBlank() || checkedHeight < revert.height || unspent.isEmpty()) return false
    val records = store.listReservations().filter { it.operationId == operationId }
    if (records.isEmpty() || records.any { it.ownerKeyId != records.first().ownerKeyId } ||
        records.map { it.noteId }.distinct().size != records.size
    ) {
        return false
    }
    if (records.any {
        it.status != NoteReservationStatus.SUBMITTED && it.status != NoteReservationStatus.UNKNOWN ||
            !it.submittedTxHash.equals(revert.txHash, true) || it.noteId !in unspent || it.metadata["relay_handed_off"] == "true"
    }
    ) {
        return false
    }
    val evidence = mapOf(
        "nullifier_unspent_confirmed" to "true",
        "tx_absent_or_failed_confirmed" to "true",
        "checked_height" to checkedHeight.toString(),
        "direct_revert_height" to revert.height.toString(),
        "tx_hash_checked" to revert.txHash
    )
    store.compareAndSetReservationStatusBatch(
        records.map {
            NoteReservationTransition(it.reservationId, it.status, NoteReservationStatus.FAILED, NoteReservationPatch(broadcastInFlight = false, metadata = evidence))
        }
    )
    return true
}
