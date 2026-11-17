package io.clairveil.reservation

public data class NoteReservationReplanEvidence(
    public val nullifierUnspentConfirmed: Boolean = false,
    public val txAbsentOrFailedConfirmed: Boolean = false,
    public val proofDiscarded: Boolean = false,
    public val authoritativeExpiryConfirmed: Boolean = false,
    public val checkedHeight: Long? = null,
    public val txHashChecked: String = ""
)
