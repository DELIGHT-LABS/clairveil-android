package io.clairveil.core.note.v2

import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind

public class V2NoteRecovery(public val envelope: V2EncryptedEnvelope, viewTag: ByteArray = ByteArray(0)) {
    private val tag = viewTag.copyOf()
    public val viewTag: ByteArray get() = tag.copyOf()
    init {
        require(
            envelope.kind == V2EnvelopeKind.DEPOSIT_NOTE && tag.isEmpty() ||
                envelope.kind == V2EnvelopeKind.TRANSFER_NOTE && tag.size == 2
        ) { "Invalid recovery kind or view tag" }
    }
}
