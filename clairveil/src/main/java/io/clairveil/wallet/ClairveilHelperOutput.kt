package io.clairveil.wallet

import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.types.Bytes32

/** Only the encrypted note envelope taken from the proof. Never a note opening, witness or signing authority. */
public class ClairveilHelperOutput(public val commitment: Bytes32, ciphertext: ByteArray, viewTag: ByteArray) {
    internal val kind: V2EnvelopeKind = HelperEffectsShape.fromTagSize(viewTag.size).kind
    private val encrypted = V2EncryptedEnvelope.decode(ciphertext, kind)
    private val tag = viewTag.copyOf()
    public val ciphertext: ByteArray get() = encrypted.toByteArray()
    public val viewTag: ByteArray get() = tag.copyOf()

    override fun toString(): String = "ClairveilHelperOutput(<redacted>)"
}
