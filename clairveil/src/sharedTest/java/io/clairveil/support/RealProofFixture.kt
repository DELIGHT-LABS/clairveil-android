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
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.AuditFieldProofSession
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.AuditProofVerifier
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.prover.v2.AuditWitnessProvider
import io.clairveil.prover.v2.GnarkAuditWitness
import io.clairveil.prover.v2.UnverifiedAuditProof
import io.clairveil.prover.v2.gnark.GnarkAuditProofVerifier
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.testing.RealAuditProofVectors
import org.json.JSONObject

/** Frozen, synthetic secrets are test-only. The default session's verifier is the real JNI engine. */
internal class RealProofFixture(
    resource: (String) -> String = { name -> requireNotNull(RealProofFixture::class.java.getResourceAsStream("/conformance/$name")).bufferedReader().use { it.readText() } },
    manifestOverride: ByteArray? = null,
    selectedKeys: Map<io.clairveil.core.proof.v2.AuditFieldCircuit, ByteArray>? = null
) {
    val vectors = RealAuditProofVectors(resource("privacy_groth16_v2_go_v0_6_1.json"))
    private val manifest = manifestOverride ?: Hex.decode(vectors.json.getString("manifest_hex"))
    val runtime = V2RuntimeFixture(JSONObject(manifest.toString(Charsets.UTF_8)).getJSONObject("circuit_set_identity")) { JSONObject(resource(it)) }
    val artifacts = if (selectedKeys != null) {
        AuditVerifierArtifacts.loadSelected(manifest, runtime.identity, selectedKeys, allowDevelopmentArtifacts = true)
    } else {
        AuditVerifierArtifacts.load(manifest, runtime.identity, vectors.cases.associate { vectors.circuit(it) to vectors.key(it) }, allowDevelopmentArtifacts = true)
    }
    val snapshots = AuditProofSnapshotSource { artifacts.snapshot(ClairveilV2RuntimeLoader(runtime.api, runtime.trust).load()) }

    suspend fun prepared(c: JSONObject): AuditProofPreparation {
        val frozen = c.getJSONObject("preparation")
        val raw = frozen.getJSONObject("intent")
        val kind = AuditKind.valueOf(frozen.getString("kind"))
        fun digest(value: String): Bytes32? = value.takeIf { it.isNotEmpty() }?.let(Bytes32::fromHex)
        val ns = raw.getJSONArray("nullifiers_hex")
        val outputs = raw.getJSONArray("outputs")
        val intent = AuditProofIntent(
            kind,
            raw.getLong("expires_at_unix"),
            digest(raw.getString("root_hex")),
            List(ns.length()) { Bytes32.fromHex(ns.getString(it)) },
            List(outputs.length()) { i ->
                val output = outputs.getJSONObject(i)
                fun bytes(name: String): ByteArray = Hex.decode(output.getString(name + "_hex"))
                V2OutputEffect(
                    Bytes32.from(bytes("commitment")), bytes("ciphertext"), bytes("view_tag"), output.getInt("user_privacy_policy"),
                    UserDisclosureMode.fromWireValue(output.getInt("user_disclosure_mode")), digest(output.getString("user_disclosure_digest_hex")),
                    bytes("user_disclosure_target_pubkey"), bytes("user_disclosure_payload"), digest(output.getString("self_full_disclosure_digest_hex")), bytes("self_view_disclosure_payload")
                )
            },
            raw.getString("public_amount").takeIf { it.isNotEmpty() }?.let(Amount128::parse),
            digest(raw.getString("public_asset_hex")),
            Hex.decode(raw.getString("principal_hex"))
        )
        val full = Hex.decode(c.getString("full_witness_hex"))
        val scalar = full.copyOfRange(12 + 23 * 32, 12 + 24 * 32)
        full.fill(0)
        val envelope = AuditEnvelopeV2.parse(kind, intent.nullifiers.size, intent.outputs.size, Hex.decode(frozen.getString("envelope_hex")))
        val provider = object : AuditEncryptionProvider {
            override fun encrypt(context: io.clairveil.core.audit.v2.AuditContextV2, plaintext: AuditPlaintext): AuditEncryption =
                AuditEncryption.fromProvider(context, envelope, AuditFieldCipher.computeRoot(context, envelope), scalar)
        }
        return try {
            // Replay the frozen envelope, not a fresh encryption. Actual private relations were proved upstream.
            AuditPlaintext(kind, List(kind.plaintextFields) { Bytes32.from(ByteArray(32)) }).use {
                AuditProofPreparation.prepare(snapshots.load(), intent, it, provider)
            }
        } finally { scalar.fill(0) }
    }

    fun session(c: JSONObject, responseProof: ByteArray = vectors.proof(c)): AuditFieldProofSession = session(c, AuditFieldProver { request -> UnverifiedAuditProof(request.publicInputs.circuit, request.artifactHash, request.publicInputs.fields, responseProof) })

    fun session(c: JSONObject, prover: AuditFieldProver, verifier: AuditProofVerifier = GnarkAuditProofVerifier()): AuditFieldProofSession = AuditFieldProofSession(
        prover = prover,
        witnesses = AuditWitnessProvider { p ->
            val raw = Hex.decode(c.getString("full_witness_hex"))
            try { GnarkAuditWitness.fromEncoded(p.publicInputs, raw) } finally { raw.fill(0) }
        },
        snapshots = snapshots,
        artifacts = artifacts,
        verifier = verifier,
        nowUnix = { 100 }
    )
}
