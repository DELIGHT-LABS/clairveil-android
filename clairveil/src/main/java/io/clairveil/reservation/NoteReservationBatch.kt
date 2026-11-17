package io.clairveil.reservation

public data class NoteReservationBatch(
    public val operationId: String,
    public val leaseOwner: String,
    public val leaseToken: String,
    public val leaseUntilMillis: Long,
    public val reservationIds: List<String>,
    public val reservations: List<NoteReservationRecord>
)
