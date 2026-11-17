package io.clairveil.reservation

public enum class NoteOperationStatus(public val wireValue: String) {
    PLANNED("Planned"),
    PROVING("Proving"),
    PROOF_READY("ProofReady"),
    SUBMITTED("Submitted"),
    SUCCEEDED("Succeeded"),
    FAILED("Failed"),
    REPLAN_REQUIRED("ReplanRequired"),
    UNKNOWN("Unknown"),
    MANUAL_REVIEW("ManualReview"),
    CONFLICT_SPENT("ConflictSpent");

    public companion object {
        public fun fromWire(value: String): NoteOperationStatus =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Unknown note operation status: $value")
    }
}
