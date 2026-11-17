package io.clairveil.reservation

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
