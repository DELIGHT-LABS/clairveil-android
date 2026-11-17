package io.clairveil.core.planning

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.note.SpendableNote

public data class TransferInputSelection(
    public val inputs: List<SpendableNote>,
    public val total: BaseUnits,
    public val isFinal: Boolean,
    public val needsZeroDummy: Boolean
)
