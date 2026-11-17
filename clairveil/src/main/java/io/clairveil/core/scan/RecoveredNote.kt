package io.clairveil.core.scan

import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteSource
import io.clairveil.core.types.Bytes32

public data class RecoveredNote(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val source: NoteSource
)
