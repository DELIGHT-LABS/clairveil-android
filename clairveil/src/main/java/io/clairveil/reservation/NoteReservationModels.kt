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

public data class NoteReservationTransition(
    public val reservationId: String,
    public val from: NoteReservationStatus,
    public val to: NoteReservationStatus,
    public val patch: NoteReservationPatch = NoteReservationPatch()
)

public data class NoteReservationFilter(
    public val statuses: Set<NoteReservationStatus>? = null,
    public val ownerKeyId: String? = null,
    public val limit: Int? = null
)

public data class NoteReservationBatch(
    public val operationId: String,
    public val leaseOwner: String,
    public val leaseToken: String,
    public val leaseUntilMillis: Long,
    public val reservationIds: List<String>,
    public val reservations: List<NoteReservationRecord>
)

public data class NoteReservationProofReadyEvidence(
    public val expectedOutputCommitment: String = "",
    public val expectedDisclosureDigest: String = "",
    public val expectedRecipientHash: String = "",
    public val expectedAmount: String = "",
    public val expectedAmountHash: String = "",
    public val expectedDenom: String = "",
    public val batchItemIndex: Int = 0,
    public val batchItemIndexKnown: Boolean = false,
    public val operationSuccessEvidenceRequired: Boolean = false
) {
    init {
        require(batchItemIndex >= 0) { "batchItemIndex must be non-negative" }
        if (operationSuccessEvidenceRequired) {
            require(expectedOutputCommitment.isNotBlank()) { "expectedOutputCommitment is required" }
            require(expectedDisclosureDigest.isNotBlank()) { "expectedDisclosureDigest is required" }
            require(expectedRecipientHash.isNotBlank()) { "expectedRecipientHash is required" }
            require(expectedAmountHash.isNotBlank()) { "expectedAmountHash is required" }
            require(expectedDenom.isNotBlank()) { "expectedDenom is required" }
        }
    }
}

public data class NoteReservationProofReadyBatchEntry(
    public val batch: NoteReservationBatch,
    public val payloadHash: String,
    public val signDocHash: String = "",
    public val txBytesHash: String = "",
    public val metadata: Map<String, String> = emptyMap(),
    public val successEvidence: NoteReservationProofReadyEvidence = NoteReservationProofReadyEvidence()
)

public data class NoteReservationReplanEvidence(
    public val nullifierUnspentConfirmed: Boolean = false,
    public val txAbsentOrFailedConfirmed: Boolean = false,
    public val proofDiscarded: Boolean = false,
    public val authoritativeExpiryConfirmed: Boolean = false,
    public val checkedHeight: Long? = null,
    public val txHashChecked: String = ""
)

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

public data class NoteReservationOperationSuccessEvidence(
    public val txHash: String = "",
    public val txBytesHash: String = "",
    public val signDocHash: String = "",
    public val outputCommitment: String = "",
    public val disclosureDigest: String = "",
    public val recipientHash: String = "",
    public val amount: String = "",
    public val amountHash: String = "",
    public val denom: String = "",
    public val batchItemIndex: Int = 0,
    public val batchItemIndexKnown: Boolean = false,
    public val txSucceeded: Boolean? = null
) {
    init {
        require(batchItemIndex >= 0) { "batchItemIndex must be non-negative" }
    }
}

public data class SubmittedReservationRef(
    public val reservationId: String,
    public val leaseOwner: String,
    public val leaseToken: String
)

public data class SpentReservationEvidence(
    public val lookupKey: String,
    public val txHash: String = "",
    public val height: Long = 0L,
    public val sequence: Long = 0L,
    public val operationSuccessEvidence: NoteReservationOperationSuccessEvidence? = null,
    public val metadata: Map<String, String> = emptyMap()
)
