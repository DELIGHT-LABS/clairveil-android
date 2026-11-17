package io.clairveil.reservation

public data class SubmittedReservationRef(
    public val reservationId: String,
    public val leaseOwner: String,
    public val leaseToken: String
)
