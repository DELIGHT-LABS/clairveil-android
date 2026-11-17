package io.clairveil.core.encoding.v2

public enum class V2EnvelopeKind(public val wireValue: Int, public val ciphertextSize: Int) {
    DEPOSIT_NOTE(1, 386),
    TRANSFER_NOTE(2, 418),
    USER_DISCLOSURE(3, 460),
    AUDIT_DISCLOSURE(4, 460),
    SELF_VIEW_DISCLOSURE(5, 460)
}
