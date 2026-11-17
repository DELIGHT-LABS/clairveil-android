package io.clairveil.reservation

public data class NoteReservationProofReadyBatchEntry(
    public val batch: NoteReservationBatch,
    public val payloadHash: String,
    public val signDocHash: String = "",
    public val txBytesHash: String = "",
    public val metadata: Map<String, String> = emptyMap(),
    public val successEvidence: NoteReservationProofReadyEvidence = NoteReservationProofReadyEvidence()
)
