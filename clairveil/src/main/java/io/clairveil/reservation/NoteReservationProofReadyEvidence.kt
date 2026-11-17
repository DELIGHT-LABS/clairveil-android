package io.clairveil.reservation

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
