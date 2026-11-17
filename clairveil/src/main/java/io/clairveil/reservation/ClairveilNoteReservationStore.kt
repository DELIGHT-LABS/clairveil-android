package io.clairveil.reservation

public interface ClairveilNoteReservationStore {
    public suspend fun listReservations(filter: NoteReservationFilter = NoteReservationFilter()): List<NoteReservationRecord>

    public suspend fun getReservation(reservationId: String): NoteReservationRecord

    public suspend fun createReservationBatch(records: List<InitialNoteReservationRecord>): List<NoteReservationRecord>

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
