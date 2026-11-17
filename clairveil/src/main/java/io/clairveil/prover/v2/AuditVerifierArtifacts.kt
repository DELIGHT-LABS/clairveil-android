package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.query.CircuitIdentity
import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.runtime.AuditCircuitIdentity
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.StrictJson
import org.json.JSONObject

/** Local VK bytes and exact manifest hash authenticated against the host's independent circuit pins. */
public class AuditVerifierArtifacts private constructor(
    public val manifestHash: Bytes32,
    identity: CircuitSetIdentity,
    private val verifyingKeys: Map<AuditFieldCircuit, ByteArray>,
    public val developmentOnly: Boolean
) {
    private val pinned = identity.copy(circuits = identity.circuits.toList())
    public val identity: CircuitSetIdentity get() = pinned.copy(circuits = pinned.circuits.toList())
    public fun verifyingKey(circuit: AuditFieldCircuit): ByteArray = requireNotNull(verifyingKeys[circuit]).copyOf()
    public fun snapshot(runtime: V2RuntimeSnapshot): AuditProofSnapshot {
        require(runtime.trust.circuitIdentity == pinned) { "Local artifact identity does not match consensus pins" }
        return AuditProofSnapshot(runtime, manifestHash)
    }
    public companion object {
        public fun load(manifestBytes: ByteArray, trustedIdentity: CircuitSetIdentity, keys: Map<AuditFieldCircuit, ByteArray>, allowDevelopmentArtifacts: Boolean = false): AuditVerifierArtifacts {
            require(manifestBytes.size in 1..1048576)
            require(keys.keys == AuditFieldCircuit.entries.toSet()) { "All four local verification keys are required" }
            // Hash and retain the same snapshot; callers still own the original mutable byte arrays.
            val ownedKeys = AuditFieldCircuit.entries.associateWith { circuit ->
                requireNotNull(keys[circuit]).also { require(it.size in 1..1048576) }.copyOf()
            }
            val owned = manifestBytes.copyOf()
            val manifest = StrictJson.parseObject(owned.toString(Charsets.UTF_8), "audit artifact manifest")
            StrictJson.requireAllowedKeys(
                manifest,
                setOf("schema_version", "generated_at", "curve", "active_set_id", "artifact_dir", "artifacts", "circuit_set_identity", "development_only"),
                setOf("schema_version", "curve", "active_set_id", "artifacts", "circuit_set_identity"),
                "audit artifact manifest"
            )
            require(manifest.get("schema_version") == "v2" && manifest.get("curve") == "BN254" && manifest.get("active_set_id") == AuditContextV2.CIRCUIT_SET_ID)
            for (name in listOf("generated_at", "artifact_dir")) if (manifest.has(name)) require(manifest.get(name) is String)
            val development = manifest.opt("development_only")?.let { require(it is Boolean); it } as? Boolean ?: false
            require(development && allowDevelopmentArtifacts) { "v0.6.1 audit-field artifacts require the development marker and explicit opt-in" }
            val identity = identity(manifest.getJSONObject("circuit_set_identity"))
            AuditCircuitIdentity.validate(identity)
            require(identity == trustedIdentity) { "Artifact identity does not match trusted circuit identity" }
            val descriptors = manifest.getJSONArray("artifacts")
            require(descriptors.length() == 12)
            AuditFieldCircuit.entries.forEachIndexed { i, circuit ->
                val stem = circuit.circuitId.replace('-', '_')
                val pin = identity.circuits[i]
                require(pin.publicInputSchemaSha256 == circuit.publicInputSchemaSha256) { "Unsupported PI23 schema" }
                listOf("r1cs" to "r1cs", "proving_key" to "pk", "verifying_key" to "vk").forEachIndexed { offset, (type, suffix) ->
                    val descriptor = descriptors.getJSONObject(3 * i + offset)
                    StrictJson.requireExactKeys(descriptor, setOf("circuit_id", "artifact_type", "filename", "checksum_env", "sha256"), "artifact descriptor")
                    require(descriptor.get("circuit_id") == circuit.circuitId && descriptor.get("artifact_type") == type)
                    require(descriptor.get("filename") == "privacy_${stem}_$suffix.bin" && descriptor.get("checksum_env") == "CLAIRVEIL_${stem.uppercase()}_${suffix.uppercase()}_SHA256")
                    val hash = descriptor.get("sha256") as? String ?: error("Missing artifact digest")
                    require(hash.matches(Regex("[0-9a-f]{64}")))
                    if (type == "verifying_key") require(hash == pin.verifyingKeySha256 && hash == Hex.encode(CryptoPrimitives.sha256(ownedKeys.getValue(circuit)))) { "Local VK checksum mismatch" }
                }
            }
            return AuditVerifierArtifacts(Bytes32.from(CryptoPrimitives.sha256(owned)), identity, ownedKeys, development)
        }
        private fun identity(json: JSONObject): CircuitSetIdentity {
            StrictJson.requireExactKeys(json, setOf("schema_version", "circuit_set_id", "curve", "circuits"), "circuit identity")
            val circuits = json.getJSONArray("circuits")
            return CircuitSetIdentity(
                json.getString("schema_version"),
                json.getString("circuit_set_id"),
                json.getString("curve"),
                List(circuits.length()) {
                    val entry = circuits.getJSONObject(it)
                    StrictJson.requireExactKeys(entry, setOf("circuit_id", "verifying_key_sha256", "public_input_schema_sha256"), "circuit identity entry")
                    CircuitIdentity(entry.getString("circuit_id"), entry.getString("verifying_key_sha256"), entry.getString("public_input_schema_sha256"))
                }
            )
        }
    }
}
