package io.clairveil.support

import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditEncryption
import io.clairveil.core.audit.v2.AuditEncryptionProvider
import io.clairveil.core.audit.v2.AuditEnvelopeV2
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.prover.v2.GnarkAuditWitness
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject

internal class V2ProofFixture {
    val json = JSONObject(requireNotNull(javaClass.getResourceAsStream("/conformance/privacy_prover_v2_go_v0_6_1.json")).bufferedReader().use { it.readText() })
    val manifest = Hex.decode(json.getString("manifest_hex"))
    val manifestJson = JSONObject(manifest.toString(Charsets.UTF_8))
    val runtime = V2RuntimeFixture(manifestJson.getJSONObject("circuit_set_identity")).also { it.manifestAvailable = false }
    val keys = AuditFieldCircuit.entries.associateWith { Hex.decode(json.getJSONObject("verifying_keys").getString(it.circuitId)) }
    val artifacts = AuditVerifierArtifacts.load(manifest, runtime.identity, keys, allowDevelopmentArtifacts = true)
    suspend fun snapshot(): AuditProofSnapshot = artifacts.snapshot(ClairveilV2RuntimeLoader(runtime.api, runtime.trust).load())
    fun case(kind: AuditKind): JSONObject = json.getJSONArray("cases").getJSONObject(kind.wireValue - 1)
    suspend fun prepared(kind: AuditKind): AuditProofPreparation {
        val c = case(kind)
        val intent = intent(kind)
        val provider = object : AuditEncryptionProvider {
            override fun encrypt(context: io.clairveil.core.audit.v2.AuditContextV2, plaintext: AuditPlaintext): AuditEncryption {
                val envelope = AuditEnvelopeV2.parse(kind, intent.nullifiers.size, intent.outputs.size, Hex.decode(c.getString("envelope_hex")))
                val scalar = Hex.decode(c.getString("private_hex")).copyOf(32)
                return try { AuditEncryption.fromProvider(context, envelope, AuditFieldCipher.computeRoot(context, envelope), scalar) } finally { scalar.fill(0) }
            }
        }
        return AuditPlaintext(kind, List(kind.plaintextFields) { Bytes32.from(ByteArray(32)) }).use {
            AuditProofPreparation.prepare(snapshot(), intent, it, provider)
        }
    }
    fun intent(kind: AuditKind): AuditProofIntent {
        val i = case(kind).getJSONObject("intent")
        val outputs = i.getJSONArray("Outputs")
        val inputs = i.getJSONArray("Inputs")
        return AuditProofIntent(
            kind,
            i.getLong("ExpiresAtUnix"),
            bytes(i, "Root").takeIf { it.isNotEmpty() }?.let(Bytes32::from),
            List(inputs.length()) { Bytes32.from(Base64.decode(inputs.getString(it))) },
            List(outputs.length()) { output(outputs.getJSONObject(it)) },
            i.getString("Amount").takeIf { it.isNotEmpty() }?.let { Amount128.parse(it.removeSuffix("uclair")) },
            bytes(i, "PublicAsset").takeIf { it.isNotEmpty() }?.let(Bytes32::from),
            bytes(i, "Principal")
        )
    }
    fun witness(prepared: AuditProofPreparation): GnarkAuditWitness = GnarkAuditWitness.fromFields(prepared.publicInputs, Hex.decode(case(prepared.intent.kind).getString("private_hex")))
    fun response(kind: AuditKind): String = case(kind).getJSONObject("response").toString()
    private fun output(j: JSONObject) = V2OutputEffect(
        Bytes32.from(bytes(j, "commitment")), bytes(j, "ciphertext"), bytes(j, "view_tag"), j.optInt("user_privacy_policy"),
        UserDisclosureMode.fromWireValue(j.optInt("user_disclosure_mode")), bytes(j, "user_disclosure_digest").takeIf { it.isNotEmpty() }?.let(Bytes32::from),
        bytes(j, "user_disclosure_target_pubkey"), bytes(j, "user_disclosure_payload"), bytes(j, "self_full_disclosure_digest").takeIf { it.isNotEmpty() }?.let(Bytes32::from), bytes(j, "self_view_disclosure_payload")
    )
    private fun bytes(json: JSONObject, key: String): ByteArray = if (json.isNull(key)) ByteArray(0) else Base64.decode(json.getString(key))
}
