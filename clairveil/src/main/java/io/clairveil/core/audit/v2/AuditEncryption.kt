package io.clairveil.core.audit.v2

import io.clairveil.core.encoding.v2.V2Encoding

/** One attempt's public envelope/root and private encryption scalar. No implicit persistence. */
public class AuditEncryption internal constructor(
    public val envelope: AuditEnvelopeV2,
    public val root: AuditCipherRoot,
    scalar: ByteArray
) : AutoCloseable {
    private val secret = scalar.copyOf()
    private var closed = false

    @Synchronized
    public fun exportWitnessScalar(): ByteArray {
        check(!closed) { "Audit encryption witness was cleared" }
        return secret.copyOf()
    }
    public fun authorization(context: AuditContextV2): AuditAuthorizationV2 =
        AuditAuthorizationV2(context.key.keyId, V2Encoding.field(context.publicInputs[4].toByteArray()), envelope).also {
            it.validate(context)
            require(AuditFieldCipher.computeRoot(context, envelope) == root) { "Cannot rebind an audit encryption to another context" }
        }

    @Synchronized
    override fun close() {
        secret.fill(0)
        closed = true
    }
    override fun toString(): String = "AuditEncryption(<redacted>)"
    public companion object {
        /** Native providers own scalar validation; the public binding is checked here without reducing secrets. */
        public fun fromProvider(context: AuditContextV2, envelope: AuditEnvelopeV2, root: AuditCipherRoot, witnessScalar: ByteArray): AuditEncryption {
            require(witnessScalar.size == 32) { "Audit scalar witness must be 32 bytes" }
            require(AuditFieldCipher.computeRoot(context, envelope) == root) { "Audit provider root mismatch" }
            return AuditEncryption(envelope, root, witnessScalar)
        }
    }
}
