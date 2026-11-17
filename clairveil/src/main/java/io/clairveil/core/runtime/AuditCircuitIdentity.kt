package io.clairveil.core.runtime

import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.query.CircuitSetIdentity
import java.io.ByteArrayOutputStream

/** Canonical encoding of the pinned public identity, matching the tagged generated protobuf Marshal. */
public object AuditCircuitIdentity {
    private val ids = listOf("deposit-audit-field-u128-v1", "spend-audit-field-u128-v1", "joinsplit-2x2-audit-field-u128-v1", "batch-joinsplit-16x32-audit-field-u128-v1")
    public fun validate(identity: CircuitSetIdentity) {
        require(identity.schemaVersion == "v1" && identity.circuitSetId == AuditContextV2.CIRCUIT_SET_ID && identity.curve == "BN254")
        require(identity.circuits.map { it.circuitId } == ids)
        identity.circuits.forEach {
            require(it.verifyingKeySha256.matches(Regex("[0-9a-f]{64}")) && it.publicInputSchemaSha256.matches(Regex("[0-9a-f]{64}")))
        }
    }
    public fun encode(identity: CircuitSetIdentity): ByteArray {
        validate(identity)
        fun varint(out: ByteArrayOutputStream, input: Int) {
            var value = input
            while (value >= 128) { out.write((value and 127) or 128); value = value ushr 7 }
            out.write(value)
        }
        fun field(out: ByteArrayOutputStream, number: Int, bytes: ByteArray) {
            varint(out, (number shl 3) or 2)
            varint(out, bytes.size)
            out.write(bytes, 0, bytes.size)
        }
        return ByteArrayOutputStream().apply {
            field(this, 1, identity.schemaVersion.encodeToByteArray())
            field(this, 2, identity.circuitSetId.encodeToByteArray())
            field(this, 3, identity.curve.encodeToByteArray())
            identity.circuits.forEach { circuit ->
                val nested = ByteArrayOutputStream().apply {
                    field(this, 1, circuit.circuitId.encodeToByteArray())
                    field(this, 2, circuit.verifyingKeySha256.encodeToByteArray())
                    field(this, 3, circuit.publicInputSchemaSha256.encodeToByteArray())
                }.toByteArray()
                field(this, 4, nested)
            }
        }.toByteArray()
    }
}
