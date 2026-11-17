package io.clairveil.core.audit.v2

import io.clairveil.core.account.ShieldedPublicKey
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32
import java.nio.ByteBuffer

/** Structural validation only. Authentication additionally requires the context, key and tag. */
public class AuditEnvelopeV2 private constructor(
    public val kind: AuditKind,
    public val inputCount: Int,
    public val outputCount: Int,
    nonce: ByteArray,
    public val ephemeral: ShieldedPublicKey,
    ciphertext: List<Bytes32>,
    public val tag: Bytes32
) {
    private val nonceValue = nonce.copyOf()
    private val cipher = ciphertext.toList()
    public val nonce: ByteArray get() = nonceValue.copyOf()
    public val ciphertext: List<Bytes32> get() = cipher.toList()
    public fun toByteArray(): ByteArray = ByteBuffer.allocate(kind.envelopeSize).apply {
        put(header(kind, inputCount, outputCount))
        put(nonceValue)
        put(V2Encoding.field(ephemeral.x))
        put(V2Encoding.field(ephemeral.y))
        for (field in cipher) put(field.toByteArray())
        put(tag.toByteArray())
    }.array()
    public companion object {
        internal fun create(context: AuditContextV2, nonce: ByteArray, ephemeral: ShieldedPublicKey, ciphertext: List<Bytes32>, tag: Bytes32): AuditEnvelopeV2 {
            V2Encoding.point(ephemeral)
            require(nonce.size == 16 && ciphertext.size == context.kind.plaintextFields)
            (ciphertext + tag).forEach { V2Encoding.field(it.toByteArray()) }
            return AuditEnvelopeV2(context.kind, context.inputCount, context.outputCount, nonce, ephemeral, ciphertext, tag)
        }
        public fun parse(kind: AuditKind, inputs: Int, outputs: Int, bytes: ByteArray): AuditEnvelopeV2 {
            kind.validateCounts(inputs, outputs)
            require(bytes.size == kind.envelopeSize) { "Audit envelope size mismatch" }
            require(bytes.copyOf(32).contentEquals(header(kind, inputs, outputs))) { "Audit envelope header mismatch" }
            val point = V2Encoding.point(V2Encoding.field(bytes.copyOfRange(48, 80)), V2Encoding.field(bytes.copyOfRange(80, 112)))
            val fields = List(kind.plaintextFields + 1) { i ->
                Bytes32.from(bytes.copyOfRange(112 + i * 32, 144 + i * 32)).also { V2Encoding.field(it.toByteArray()) }
            }
            return AuditEnvelopeV2(kind, inputs, outputs, bytes.copyOfRange(32, 48), point, fields.dropLast(1), fields.last())
        }
        private fun header(kind: AuditKind, inputs: Int, outputs: Int): ByteArray {
            kind.validateCounts(inputs, outputs)
            return ByteBuffer.allocate(32).apply {
                put(V2Encoding.tag("clairveil.audit.envelope.v1"))
                putShort(2)
                putShort(2)
                put(kind.wireValue.toByte())
                put(inputs.toByte())
                put(outputs.toByte())
                put(ByteArray(9))
            }.array()
        }
    }
}
