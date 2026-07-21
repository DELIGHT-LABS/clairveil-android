package io.clairveil.prover

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.EdwardsPoint
import io.clairveil.core.GoClairveilCompat
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedTransferPayload
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject

internal object ProverJson {
    fun encodeDepositRequest(request: DepositProverRequest): String {
        return JSONObject()
            .put("version", request.requestVersion)
            .put("assignment", depositAssignmentJson(request))
            .toString()
    }

    fun encodeTransferRequest(request: TransferProverRequest): String {
        return JSONObject()
            .put("version", request.requestVersion)
            .put("payload", transferPayloadJson(request.payload))
            .toString()
    }

    fun encodeWithdrawRequest(request: WithdrawProverRequest): String {
        return JSONObject()
            .put("version", request.requestVersion)
            .put("payload", withdrawPayloadJson(request.payload))
            .toString()
    }

    fun encodeBatchTransferRequest(request: BatchTransferProverRequest): String {
        return JSONObject()
            .put("version", request.requestVersion)
            .put("payload", request.payload.toJsonObject())
            .toString()
    }

    fun decodeDepositProof(response: String): DepositProof {
        val json = parse(response)
        val proof = json.optJSONObject("proof") ?: json
        return DepositProof(
            responseVersion = proof.optString("response_version", proof.optString("version", json.optString("version"))),
            proofBytes = parseBytes(proof.optString("proof").ifBlank { requiredString(proof, "proof_hex") }),
            publicInputs = parsePublicInputs(proof)
        )
    }

    fun decodeTransferProof(response: String): TransferProof {
        val json = parse(response)
        val proof = json.optJSONObject("proof") ?: json
        return TransferProof(
            responseVersion = proof.optString("response_version", proof.optString("version", json.optString("version"))),
            payloadHash = Bytes32.fromHex(requiredString(proof, "payload_hash")),
            proofBytes = parseBytes(proof.optString("proof").ifBlank { requiredString(proof, "proof_hex") }),
            publicInputs = parsePublicInputs(proof)
        )
    }

    fun decodeWithdrawProof(response: String): WithdrawProof {
        val json = parse(response)
        val proof = json.optJSONObject("proof") ?: json
        return WithdrawProof(
            responseVersion = proof.optString("response_version", proof.optString("version", json.optString("version"))),
            payloadHash = Bytes32.fromHex(requiredString(proof, "payload_hash")),
            proofBytes = parseBytes(proof.optString("proof").ifBlank { requiredString(proof, "proof_hex") }),
            publicInputs = parsePublicInputs(proof)
        )
    }

    fun decodeBatchTransferProof(response: String): PreparedBatchTransferProof {
        val json = parse(response)
        val proof = json.optJSONObject("proof") ?: json
        return PreparedBatchTransferProof(
            version = proof.optString("version", ""),
            requestPayloadHash = proof.optString("request_payload_hash", proof.optString("payload_hash", "")),
            proofBytes = parseBytesFlexible(proof.optString("proof").ifBlank { requiredString(proof, "proof_hex") }),
            circuitSetId = proof.optString("circuit_set_id", ""),
            artifactChecksum = proof.optString("artifact_checksum", "")
        )
    }

    private fun transferPayloadJson(payload: TransferPayload): JSONObject =
        PreparedTransferPayload.fromTransferPayload(payload).toJsonObject()

    private fun depositAssignmentJson(request: DepositProverRequest): JSONObject =
        JSONObject()
            .put("commitment_hex", request.commitment.toHex())
            .put("amount", request.amount.value.toString())
            .put("asset_denom", request.assetId.value)
            .put("asset_id_hex", GoClairveilCompat.canonicalHex(GoClairveilCompat.assetIdField(request.assetId.value)))
            .put("randomness_hex", request.randomness.toHex())
            .put("spend_pubkey_hex", Hex.encode(request.receiverSpendPubKey))
            .put("view_pubkey_hex", Hex.encode(request.receiverViewPubKey))

    private fun withdrawPayloadJson(payload: WithdrawPayload): JSONObject {
        val note = payload.input.note ?: throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Prepared withdraw input is missing its note witness"
        )
        return JSONObject()
            .put("version", payload.version)
            .put("root_hex", payload.root.toHex())
            .put("nullifier_hex", payload.input.nullifier.toHex())
            .put("amount", payload.input.amount.value.toString())
            .put("asset_denom", payload.assetDenom)
            .put("asset_id_hex", GoClairveilCompat.canonicalHex(note.assetField))
            .put("recipient", payload.transparentRecipient)
            .put("recipient_bytes_hex", Hex.encode(payload.recipientBytes))
            .put("chain_id", payload.chainId)
            .put("expires_at_unix", payload.expiresAtUnix)
            .put("note_randomness_hex", GoClairveilCompat.canonicalHex(note.randomness))
            .put("spend_pubkey_hex", GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)))
            .put("view_pubkey_hex", GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)))
            .put("merkle_path", JSONArray(payload.input.merklePath.siblings.map { it.toHex() }))
            .put("merkle_path_helper", JSONArray(payload.input.merklePath.helpers()))
            .put("spend_intent_signature_hex", Hex.encode(payload.spendNoteHashSignature))
            .put("payload_hash", payload.payloadHash().toHex())
    }

    private fun parse(response: String): JSONObject {
        return try {
            JSONObject(response)
        } catch (e: Exception) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Malformed prover response", e)
        }
    }

    private fun requiredString(json: JSONObject, key: String): String {
        val value = json.optString(key, "")
        if (value.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Missing prover response field: $key")
        }
        return value
    }

    private fun parseBytes(value: String): ByteArray = Hex.decode(value)

    private fun parseBytesFlexible(value: String): ByteArray {
        val trimmed = value.trim()
        val hexLike = trimmed.length % 2 == 0 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return if (hexLike) Hex.decode(trimmed) else Base64.decode(trimmed)
    }

    private fun parsePublicInputs(json: JSONObject): List<Bytes32> {
        val array: JSONArray = json.optJSONArray("public_inputs") ?: return emptyList()
        return List(array.length()) { index -> Bytes32.fromHex(array.getString(index)) }
    }

    private fun MerklePath.helpers(): List<Int> =
        pathHelper.takeIf { it.isNotEmpty() }
            ?: List(siblings.size) { depth -> ((leafIndex ushr depth) and 1L).toInt() }
}
