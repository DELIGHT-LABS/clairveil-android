package io.clairveil.reservation

public data class InitialNoteReservationRecord(
    public val reservationId: String,
    public val operationId: String,
    public val ownerKeyId: String,
    public val nullifierLookupKey: String,
    public val nullifierLookupKeyId: String,
    public val kind: String,
    public val noteId: String,
    public val amount: String,
    public val txHash: String = "",
    public val height: Long = 0L,
    public val sequence: Long = 0L,
    public val metadata: Map<String, String> = emptyMap()
)
