package io.clairveil.reservation

public data class NoteReservationPatch(
    public val leaseOwner: String? = null,
    public val leaseToken: String? = null,
    public val leaseUntilMillis: Long? = null,
    public val lastHeartbeatAtMillis: Long? = null,
    public val payloadHash: String? = null,
    public val expectedOutputCommitment: String? = null,
    public val expectedDisclosureDigest: String? = null,
    public val expectedRecipientHash: String? = null,
    public val expectedAmount: String? = null,
    public val expectedAmountHash: String? = null,
    public val expectedDenom: String? = null,
    public val batchItemIndex: Int? = null,
    public val batchItemIndexKnown: Boolean? = null,
    public val operationSuccessEvidenceRequired: Boolean? = null,
    public val signDocHash: String? = null,
    public val txBytesHash: String? = null,
    public val submittedTxHash: String? = null,
    public val broadcastAttemptCount: Int? = null,
    public val broadcastInFlight: Boolean? = null,
    public val lastBroadcastError: String? = null,
    public val metadata: Map<String, String> = emptyMap()
)
