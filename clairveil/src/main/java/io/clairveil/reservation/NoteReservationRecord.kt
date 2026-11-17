package io.clairveil.reservation

public data class NoteReservationRecord(
    public val reservationId: String,
    public val operationId: String,
    public val ownerKeyId: String,
    public val nullifierLookupKey: String,
    public val nullifierLookupKeyId: String,
    public val status: NoteReservationStatus,
    public val kind: String,
    public val noteId: String,
    public val amount: String,
    public val txHash: String,
    public val height: Long,
    public val sequence: Long,
    public val leaseOwner: String = "",
    public val leaseToken: String = "",
    public val leaseUntilMillis: Long = 0L,
    public val lastHeartbeatAtMillis: Long = 0L,
    public val payloadHash: String = "",
    public val expectedOutputCommitment: String = "",
    public val expectedDisclosureDigest: String = "",
    public val expectedRecipientHash: String = "",
    public val expectedAmount: String = "",
    public val expectedAmountHash: String = "",
    public val expectedDenom: String = "",
    public val batchItemIndex: Int = 0,
    public val batchItemIndexKnown: Boolean = false,
    public val operationSuccessEvidenceRequired: Boolean = false,
    public val signDocHash: String = "",
    public val txBytesHash: String = "",
    public val submittedTxHash: String = "",
    public val broadcastAttemptCount: Int = 0,
    public val broadcastInFlight: Boolean = false,
    public val lastBroadcastError: String = "",
    public val createdAtMillis: Long = 0L,
    public val updatedAtMillis: Long = 0L,
    public val metadata: Map<String, String> = emptyMap()
) {
    init {
        require(reservationId.isNotBlank()) { "reservationId must not be blank" }
        require(operationId.isNotBlank()) { "operationId must not be blank" }
        require(ownerKeyId.isNotBlank()) { "ownerKeyId must not be blank" }
        require(nullifierLookupKey.isNotBlank()) { "nullifierLookupKey must not be blank" }
        require(nullifierLookupKeyId.isNotBlank()) { "nullifierLookupKeyId must not be blank" }
        require(kind.isNotBlank()) { "kind must not be blank" }
        require(noteId.isNotBlank()) { "noteId must not be blank" }
    }
}
