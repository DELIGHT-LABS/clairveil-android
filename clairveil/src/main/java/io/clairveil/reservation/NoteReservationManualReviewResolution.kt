package io.clairveil.reservation

public data class NoteReservationManualReviewResolution(
    public val target: NoteReservationStatus,
    public val operatorId: String,
    public val approvalReference: String,
    public val reason: String = "",
    public val metadata: Map<String, String> = emptyMap()
) {
    init {
        require(target in setOf(NoteReservationStatus.RELEASED, NoteReservationStatus.REPLAN_REQUIRED, NoteReservationStatus.FAILED)) {
            "ManualReview resolution target must be Released, ReplanRequired, or Failed"
        }
        require(operatorId.isNotBlank()) { "operatorId must not be blank" }
        require(approvalReference.isNotBlank()) { "approvalReference must not be blank" }
    }
}
