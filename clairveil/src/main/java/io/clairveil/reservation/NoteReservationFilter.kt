package io.clairveil.reservation

public data class NoteReservationFilter(
    public val statuses: Set<NoteReservationStatus>? = null,
    public val ownerKeyId: String? = null,
    public val limit: Int? = null
)
