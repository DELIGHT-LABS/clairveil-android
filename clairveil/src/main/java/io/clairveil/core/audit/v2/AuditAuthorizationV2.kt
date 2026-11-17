package io.clairveil.core.audit.v2

import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

/** Public V2 message data; mandatory on deposit, withdraw, transfer and batch. */
public class AuditAuthorizationV2(
    public val keyId: Bytes32,
    public val epoch: BigInteger,
    public val envelope: AuditEnvelopeV2
) {
    init { require(epoch.signum() > 0 && epoch.bitLength() <= 64) { "Audit epoch must be a positive uint64" } }
    public fun validate(context: AuditContextV2) {
        require(keyId == context.key.keyId && epoch == V2Encoding.field(context.publicInputs[4].toByteArray())) { "Audit authorization key/epoch mismatch" }
        require(envelope.kind == context.kind && envelope.inputCount == context.inputCount && envelope.outputCount == context.outputCount) { "Audit authorization context mismatch" }
    }
}
