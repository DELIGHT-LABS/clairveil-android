package io.clairveil.prover

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.EdwardsPoint
import io.clairveil.core.GoClairveilCompat
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload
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

    private fun transferPayloadJson(payload: TransferPayload): JSONObject =
        JSONObject()
            .put("version", payload.version)
            .put("creator", payload.creator)
            .put("root_hex", payload.root.toHex())
            .put("asset_id_hex", GoClairveilCompat.canonicalHex(payload.inputs.first().note!!.assetField))
            .put(
                "inputs",
                JSONArray(
                    payload.inputs.map { input ->
                        val note = input.note ?: throw ClairveilException(
                            ClairveilErrorCode.INVALID_PAYLOAD,
                            "Prepared transfer input is missing its note witness"
                        )
                        JSONObject()
                            .put("amount", input.amount.value.toString())
                            .put("randomness_hex", GoClairveilCompat.canonicalHex(note.randomness))
                            .put("spend_pubkey_hex", GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)))
                            .put("view_pubkey_hex", GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)))
                            .put("merkle_path", JSONArray(input.merklePath.siblings.map { it.toHex() }))
                            .put("merkle_path_helper", JSONArray(input.merklePath.helpers()))
                            .put("note_hash_signature_hex", Hex.encode(input.noteHashSignature))
                            .put("nullifier_hex", input.nullifier.toHex())
                    }
                )
            )
            .put(
                "outputs",
                JSONArray(
                    payload.outputs.map { output ->
                        val note = output.note
                        JSONObject()
                            .put("amount", note.amount.value.toString())
                            .put("randomness_hex", GoClairveilCompat.canonicalHex(note.randomness))
                            .put("spend_pubkey_hex", GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)))
                            .put("view_pubkey_hex", GoClairveilCompat.encodePointHex(EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)))
                            .put("commitment_hex", output.commitment.toHex())
                    }
                )
            )
            .put("cipher_text_hexes", JSONArray(payload.outputs.map { Hex.encode(it.encryptedNote.toByteArray()) }))
            .put("user_privacy_policy", payload.userPrivacyPolicy)
            .put("user_disclosure_mode", payload.userDisclosureMode)
            .put("user_disclosure_digest_hex", payload.preparedUserDisclosure.digest?.toHex().orEmpty())
            .put("user_disclosure_target_pubkey_hex", Hex.encode(payload.preparedUserDisclosure.targetPubKey))
            .put("user_disclosure_payload_hex", Hex.encode(payload.preparedUserDisclosure.payload))
            .put("audit_disclosure_digest_hex", payload.preparedAuditDisclosure.digest?.toHex().orEmpty())
            .put("audit_disclosure_target_pubkey_hex", Hex.encode(payload.preparedAuditDisclosure.targetPubKey))
            .put("audit_disclosure_payload_hex", Hex.encode(payload.preparedAuditDisclosure.payload))
            .put("self_view_disclosure_digest_hex", payload.preparedSelfViewDisclosure.digest?.toHex().orEmpty())
            .put("self_view_disclosure_payload_hex", Hex.encode(payload.preparedSelfViewDisclosure.payload))
            .put("view_tag_hexes", JSONArray(payload.viewTags.map { Hex.encode(it) }))
            .put("payload_hash", payload.payloadHash().toHex())

    private fun depositAssignmentJson(request: DepositProverRequest): JSONObject =
        JSONObject()
            .put("commitment_hex", request.commitment.toHex())
            .put("amount", request.amount.value.toString())
            .put("asset_denom", request.assetId.value)
            .put("asset_id_hex", GoClairveilCompat.canonicalHex(GoClairveilCompat.hashString(request.assetId.value)))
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
            .put("spend_note_hash_signature_hex", Hex.encode(payload.spendNoteHashSignature))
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

    private fun parsePublicInputs(json: JSONObject): List<Bytes32> {
        val array: JSONArray = json.optJSONArray("public_inputs") ?: return emptyList()
        return List(array.length()) { index -> Bytes32.fromHex(array.getString(index)) }
    }

    private fun MerklePath.helpers(): List<Int> =
        pathHelper.takeIf { it.isNotEmpty() }
            ?: List(siblings.size) { depth -> ((leafIndex ushr depth) and 1L).toInt() }
}
