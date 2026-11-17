package io.clairveil.prover.v2

import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditPublicInputs
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Owned full witness. Canonical encoding/public binding is not proof that private constraints hold. */
public class GnarkAuditWitness private constructor(public val publicInputs: AuditPublicInputs, raw: ByteArray) : AutoCloseable {
    private val encoded = raw.copyOf()
    private var closed = false

    @Synchronized
    public fun exportBytes(): ByteArray { check(!closed) { "Witness was cleared" }; return encoded.copyOf() }
    public fun validateFor(prepared: AuditProofPreparation) {
        require(publicInputs.circuit == prepared.publicInputs.circuit && publicInputs.fields == prepared.publicInputs.fields)
        val raw = exportBytes()
        var scalar: ByteArray? = null
        fun equalAt(offset: Int, expected: ByteArray): Boolean {
            var difference = 0
            expected.forEachIndexed { i, value -> difference = difference or (raw[offset + i].toInt() xor value.toInt()) }
            return difference == 0
        }
        try {
            scalar = prepared.exportWitnessScalar()
            require(equalAt(12 + 23 * 32, scalar)) { "Witness encryption scalar mismatch" }
            require(equalAt(12 + 24 * 32, ByteArray(16) + prepared.envelope.nonce)) { "Witness audit nonce mismatch" }
        } finally { raw.fill(0); scalar?.fill(0) }
    }

    @Synchronized
    override fun close() { encoded.fill(0); closed = true }
    override fun toString(): String = "GnarkAuditWitness(<redacted>)"
    public companion object {
        /** Copies canonical 32-byte secret fields in tagged gnark schema order, without BigInteger conversion. */
        public fun fromFields(publicInputs: AuditPublicInputs, privateFields: ByteArray): GnarkAuditWitness {
            require(privateFields.size == publicInputs.circuit.secretFieldCount * 32)
            val raw = ByteBuffer.allocate(12 + (23 + publicInputs.circuit.secretFieldCount) * 32).apply {
                putInt(23); putInt(publicInputs.circuit.secretFieldCount); putInt(23 + publicInputs.circuit.secretFieldCount)
                publicInputs.fields.forEach { put(it.toByteArray()) }; put(privateFields)
            }.array()
            return try { fromEncoded(publicInputs, raw) } finally { raw.fill(0) }
        }
        public fun fromEncoded(publicInputs: AuditPublicInputs, encoded: ByteArray): GnarkAuditWitness {
            require(encoded.size == 12 + (23 + publicInputs.circuit.secretFieldCount) * 32)
            val raw = encoded.copyOf()
            try {
                val secret = publicInputs.circuit.secretFieldCount
                require(raw.size == 12 + (23 + secret) * 32) { "Invalid complete gnark witness length" }
                val buffer = ByteBuffer.wrap(raw)
                require(buffer.int == 23 && buffer.int == secret && buffer.int == 23 + secret) { "Invalid gnark witness counts" }
                val modulus = GoClairveilCompat.fieldModulus.toByteArray().let { if (it.size > 32) it.copyOfRange(1, it.size) else it }
                repeat(23 + secret) { index ->
                    val field = ByteArray(32).also(buffer::get)
                    try {
                        var comparison = 0
                        for (i in 0..31) { if (comparison == 0) comparison = (field[i].toInt() and 255).compareTo(modulus[i].toInt() and 255) }
                        require(comparison < 0) { "Noncanonical witness field" }
                        if (index < 23) require(MessageDigest.isEqual(field, publicInputs.fields[index].toByteArray())) { "Witness public inputs mismatch" }
                    } finally { field.fill(0) }
                }
                return GnarkAuditWitness(publicInputs, raw)
            } finally { raw.fill(0) }
        }
        public fun publicWitnessBytes(inputs: AuditPublicInputs): ByteArray = ByteBuffer.allocate(12 + 23 * 32).apply {
            putInt(23); putInt(0); putInt(23); inputs.fields.forEach { put(it.toByteArray()) }
        }.array()
    }
}
