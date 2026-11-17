package io.clairveil.core.audit.v2

import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32

public data class AuditCipherRoot(public val left: Bytes32, public val right: Bytes32) {
    init {
        V2Encoding.field(left.toByteArray())
        V2Encoding.field(right.toByteArray())
    }
}
