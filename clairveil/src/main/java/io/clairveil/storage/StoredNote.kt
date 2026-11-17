package io.clairveil.storage

import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.note.NoteSource
import io.clairveil.core.types.Bytes32

public data class StoredNote(
    public val chainId: String,
    public val commitment: Bytes32,
    public val note: ClairveilNote,
    public val state: NoteSpendState = NoteSpendState.UNVERIFIED,
    public val merklePath: MerklePath? = null,
    public val nullifier: Bytes32? = null,
    public val source: NoteSource? = note.source,
    public val spentAtHeightOrBlock: Long? = null,
    public val format: ClairveilNoteFormat = ClairveilNoteFormat.AUDIT_V2
) {
    init {
        require(chainId.isNotBlank()) { "chainId must not be blank" }
    }
}
