package io.clairveil.support

import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditProofPreparation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Only synthetic test preparations; this is deliberately not a wallet serialization API. */
internal fun exportAuditPreparationFixture(prepared: AuditProofPreparation, directory: File) {
    val intent = prepared.intent
    val json = JSONObject()
        .put("kind", intent.kind.name)
        .put("envelope_hex", Hex.encode(prepared.envelope.toByteArray()))
        .put(
            "intent",
            JSONObject()
                .put("expires_at_unix", intent.expiresAtUnix)
                .put("root_hex", intent.merkleRoot?.toHex().orEmpty())
                .put("nullifiers_hex", JSONArray(intent.nullifiers.map { it.toHex() }))
                .put("public_amount", intent.publicAmount?.toBaseUnits()?.value?.toString().orEmpty())
                .put("public_asset_hex", intent.publicAsset?.toHex().orEmpty())
                .put("principal_hex", Hex.encode(intent.principal))
                .put(
                    "outputs",
                    JSONArray(
                        intent.outputs.map { output ->
                            JSONObject()
                                .put("commitment_hex", output.commitment.toHex())
                                .put("ciphertext_hex", Hex.encode(output.ciphertext))
                                .put("view_tag_hex", Hex.encode(output.viewTag))
                                .put("user_privacy_policy", output.userPrivacyPolicy)
                                .put("user_disclosure_mode", output.userDisclosureMode.wireValue)
                                .put("user_disclosure_digest_hex", output.userDisclosureDigest?.toHex().orEmpty())
                                .put("user_disclosure_target_pubkey_hex", Hex.encode(output.userDisclosureTargetPubKey))
                                .put("user_disclosure_payload_hex", Hex.encode(output.userDisclosurePayload))
                                .put("self_full_disclosure_digest_hex", output.selfFullDisclosureDigest?.toHex().orEmpty())
                                .put("self_view_disclosure_payload_hex", Hex.encode(output.selfViewDisclosurePayload))
                        }
                    )
                )
        )
    val target = directory.resolve("metadata")
    check(target.isDirectory || target.mkdirs())
    val temporary = File.createTempFile("preparation-", ".tmp", target)
    temporary.writeText(json.toString())
    java.nio.file.Files.move(temporary.toPath(), target.resolve("${intent.kind.name}.json").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
}
