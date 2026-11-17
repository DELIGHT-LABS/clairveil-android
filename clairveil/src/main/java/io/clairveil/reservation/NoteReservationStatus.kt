package io.clairveil.reservation

public enum class NoteReservationStatus(public val wireValue: String) {
    DISCOVERED("Discovered"),
    AVAILABLE("Available"),
    RESERVED("Reserved"),
    PROVING("Proving"),
    PROOF_READY("ProofReady"),
    SUBMITTED("Submitted"),
    CONFIRMED_SPENT("ConfirmedSpent"),
    FAILED("Failed"),
    REPLAN_REQUIRED("ReplanRequired"),
    RELEASED("Released"),
    UNKNOWN("Unknown"),
    MANUAL_REVIEW("ManualReview");

    public companion object {
        public fun fromWire(value: String): NoteReservationStatus =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Unknown note reservation status: $value")
    }
}
