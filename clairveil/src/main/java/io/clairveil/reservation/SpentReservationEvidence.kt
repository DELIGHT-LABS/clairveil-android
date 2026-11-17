package io.clairveil.reservation

public data class SpentReservationEvidence(
    public val lookupKey: String,
    public val txHash: String = "",
    public val height: Long = 0L,
    public val sequence: Long = 0L,
    public val operationSuccessEvidence: NoteReservationOperationSuccessEvidence? = null,
    public val metadata: Map<String, String> = emptyMap()
)
