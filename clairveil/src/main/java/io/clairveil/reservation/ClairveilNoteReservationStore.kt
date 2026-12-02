package io.clairveil.reservation

public interface ClairveilNoteReservationStore {
    public suspend fun listReservations(filter: NoteReservationFilter = NoteReservationFilter()): List<NoteReservationRecord>

    public suspend fun getReservation(reservationId: String): NoteReservationRecord

    public suspend fun createReservationBatch(records: List<InitialNoteReservationRecord>): List<NoteReservationRecord>

    /** Atomically check every input's prior status and complete operation membership. For direct-revert evidence also compare
     * tx_hash_checked with the currently stored submitted hash and reject a relay handoff in the same transaction.
     */
    public suspend fun compareAndSetReservationStatusBatch(
        transitions: List<NoteReservationTransition>
    ): List<NoteReservationRecord>

    public suspend fun releaseReservationBatch(
        reservationIds: List<String>,
        ownerKeyId: String,
        leaseOwner: String = "",
        leaseToken: String = ""
    ): List<NoteReservationRecord>

    public suspend fun findActiveReservationByLookupKey(
        ownerKeyId: String,
        lookupKey: String
    ): NoteReservationRecord?

    public suspend fun findReservationsByLookupKey(
        ownerKeyId: String,
        lookupKey: String
    ): List<NoteReservationRecord>

    public suspend fun reconcileSpentByLookupKeys(
        ownerKeyId: String,
        spentNotes: List<SpentReservationEvidence>
    ): List<NoteReservationRecord>
}
