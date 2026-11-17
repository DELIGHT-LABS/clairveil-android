package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.StrictJson
import org.bouncycastle.util.encoders.Base64

internal object AuditFieldProofJson {
    /** Write sensitive base64 directly to owned bytes; never materialize witness in a JVM String. */
    fun encode(request: AuditFieldProofRequest): ByteArray {
        val witness = request.exportWitness()
        val secret = Base64.encode(witness)
        try {
            val inputs = request.publicInputs.fields.joinToString(",") { "\"${Base64.toBase64String(it.toByteArray())}\"" }
            val prefix = "{\"version\":\"v1\",\"circuit_set_id\":\"${AuditContextV2.CIRCUIT_SET_ID}\",\"circuit_id\":\"${request.publicInputs.circuit.circuitId}\",\"artifact_hash\":\"${Base64.toBase64String(request.artifactHash.toByteArray())}\",\"public_inputs\":[$inputs],\"witness\":\"".encodeToByteArray()
            return ByteArray(prefix.size + secret.size + 2).also { prefix.copyInto(it); secret.copyInto(it, prefix.size); it[it.lastIndex - 1] = '"'.code.toByte(); it[it.lastIndex] = '}'.code.toByte() }
        } finally { witness.fill(0); secret.fill(0) }
    }

    fun decode(raw: String): UnverifiedAuditProof = try {
        require(raw.length <= 65536)
        val json = StrictJson.parseObject(raw, "audit-field proof")
        StrictJson.requireExactKeys(json, setOf("version", "circuit_set_id", "circuit_id", "artifact_hash", "public_inputs", "proof"), "audit-field proof")
        require(json.get("version") == "v1" && json.get("circuit_set_id") == AuditContextV2.CIRCUIT_SET_ID)
        val circuit = AuditFieldCircuit.entries.single { it.circuitId == json.get("circuit_id") }
        val array = json.getJSONArray("public_inputs")
        require(array.length() == 23)
        val inputs = List(23) { Bytes32.from(binary(array.get(it), 32)).also { field -> V2Encoding.field(field.toByteArray()) } }
        val hash = Bytes32.from(binary(json.get("artifact_hash"), 32))
        require(hash != Bytes32.from(ByteArray(32)))
        UnverifiedAuditProof(circuit, hash, inputs, binary(json.get("proof"), 164))
    } catch (error: Exception) {
        throw ClairveilException(ClairveilErrorCode.INVALID_PROVER_RESPONSE, "Invalid audit-field proof response")
    }

    private fun binary(value: Any, size: Int): ByteArray {
        require(value is String && value.length <= ((size + 2) / 3) * 4)
        return Base64.decode(value).also { require(it.size == size && Base64.toBase64String(it) == value) }
    }
}
