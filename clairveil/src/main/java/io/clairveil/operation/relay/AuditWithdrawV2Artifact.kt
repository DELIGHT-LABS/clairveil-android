package io.clairveil.operation.relay

import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Bech32
import io.clairveil.prover.v2.VerifiedAuditProof
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Optional audit-withdraw-v2 wire format. Pass the verified proof returned by the approved final withdrawal's handoff(). */
public object AuditWithdrawV2Artifact {
    public fun encode(verified: VerifiedAuditProof, asset: AssetId, accountPrefix: String): ByteArray {
        val intent = verified.intent
        require(intent.kind == AuditKind.WITHDRAW && intent.publicAsset == asset.toFieldBytes()) { "Not a withdrawal for the selected asset" }
        val audit = verified.audit
        val message = JSONObject()
            .put("amount", requireNotNull(intent.publicAmount).value.toString() + asset.value)
            .put("recipient", Bech32.encode(accountPrefix, intent.principal))
            .put("root", Base64.toBase64String(requireNotNull(intent.merkleRoot).toByteArray()))
            .put("nullifier", Base64.toBase64String(intent.nullifiers.single().toByteArray()))
            .put("proof", Base64.toBase64String(verified.proof))
            .put("expires_at_unix", intent.expiresAtUnix)
            .put(
                "audit",
                JSONObject().put("key_id", Base64.toBase64String(audit.keyId.toByteArray()))
                    .put("epoch", audit.epoch).put("envelope", Base64.toBase64String(audit.envelope.toByteArray()))
            )
        return JSONObject().put("version", "audit-withdraw-v2").put("message", message)
            .put("public_inputs", JSONArray(verified.publicInputs.fields.map { Base64.toBase64String(it.toByteArray()) }))
            .put("artifact_hash", Base64.toBase64String(verified.snapshot.artifactHash.toByteArray())).toString().encodeToByteArray()
    }
}
