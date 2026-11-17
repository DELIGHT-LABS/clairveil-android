package io.clairveil.operation

import io.clairveil.storage.StoredNote

public data class PrivacyNoteInventory(
    public val tracked: List<StoredNote>,
    public val available: List<StoredNote>
)
