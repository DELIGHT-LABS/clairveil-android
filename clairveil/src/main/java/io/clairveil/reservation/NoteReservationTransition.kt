package io.clairveil.reservation

public data class NoteReservationTransition(
    public val reservationId: String,
    public val from: NoteReservationStatus,
    public val to: NoteReservationStatus,
    public val patch: NoteReservationPatch = NoteReservationPatch()
)
