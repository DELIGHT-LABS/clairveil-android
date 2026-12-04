package io.clairveil.wallet

import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.protocol.ClairveilProtocol

internal enum class HelperEffectsShape(val inputs: Int, val outputs: Int, val kind: V2EnvelopeKind, val tagSize: Int) {
    DEPOSIT(0, 1, V2EnvelopeKind.DEPOSIT_NOTE, 0),
    TRANSFER(2, 2, V2EnvelopeKind.TRANSFER_NOTE, ClairveilProtocol.VIEW_TAG_LENGTH);

    companion object {
        fun fromCounts(inputs: Int, outputs: Int): HelperEffectsShape =
            requireNotNull(entries.firstOrNull { it.inputs == inputs && it.outputs == outputs }) { "Invalid helper effect counts" }

        fun fromTagSize(tagSize: Int): HelperEffectsShape =
            requireNotNull(entries.firstOrNull { it.tagSize == tagSize }) { "Invalid helper view tag" }
    }
}
