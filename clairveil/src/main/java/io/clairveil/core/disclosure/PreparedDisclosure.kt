package io.clairveil.core.disclosure

import io.clairveil.core.types.Bytes32

public data class PreparedDisclosure(
    public val digest: Bytes32?,
    public val targetPubKey: ByteArray = ByteArray(0),
    public val payload: ByteArray = ByteArray(0)
)
