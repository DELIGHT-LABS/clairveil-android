package io.clairveil.storage

import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.types.Bytes32

public data class PrivacyNoteScope(
    public val chainId: String,
    public val pool: String,
    public val shieldedAddress: String,
    public val format: ClairveilNoteFormat = ClairveilNoteFormat.AUDIT_V2,
    public val networkDigest: Bytes32? = null
) {
    init {
        require(chainId.isNotBlank() && pool.isNotBlank() && shieldedAddress.isNotBlank()) { "Note scope must be complete" }
        require(format != ClairveilNoteFormat.AUDIT_V2 || networkDigest != null && networkDigest != Bytes32.from(ByteArray(32))) {
            "V2 note storage requires a genesis/circuit-set-bound network digest"
        }
    }
    public companion object {
        public fun auditV2(chainId: String, pool: String, shieldedAddress: String, genesisNonce: Bytes32): PrivacyNoteScope =
            PrivacyNoteScope(
                chainId,
                pool,
                shieldedAddress,
                ClairveilNoteFormat.AUDIT_V2,
                io.clairveil.core.audit.v2.AuditContextV2.networkDigest(chainId, genesisNonce)
            )
    }
}
