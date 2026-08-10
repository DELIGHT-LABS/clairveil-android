package io.clairveil.prover

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilProtocol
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
            .put("payload", depositPayloadJson(request))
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
        val json = StrictJson.parseObject(response, "deposit prover response")
        StrictJson.requireExactKeys(json, setOf("version", "proof"), "Deposit prover response")
        validateVersion(requiredString(json, "version"), "deposit prover response envelope")
        val proof = json.optJSONObject("proof")
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Missing prover response field: proof")
        StrictJson.requireExactKeys(
            proof,
            setOf("version", "note_commitment_hex", "proof_hex"),
            "Deposit prover proof"
        )
        return DepositProof(
            responseVersion = requiredString(proof, "version"),
            noteCommitment = Bytes32.fromHex(requiredLowerHex(proof, "note_commitment_hex", Bytes32.SIZE)),
            proofBytes = Hex.decode(requiredLowerHex(proof, "proof_hex", DepositProof.DEPOSIT_PROOF_WIRE_SIZE))
        )
    }

    fun decodeHttpError(response: String, statusCode: Int): ClairveilProverHttpError {
        val json = StrictJson.parseObject(response, "prover error response")
        StrictJson.requireAllowedKeys(
            json = json,
            allowed = setOf("version", "code", "message", "retryable"),
            required = setOf("version", "code", "message"),
            label = "Prover error response"
        )
        val version = requiredString(json, "version")
        val codeValue = requiredString(json, "code")
        val code = ClairveilProverHttpErrorCode.fromWireValue(codeValue)
            ?: throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Unsupported prover error response code $codeValue"
            )
        val retryable = json.optBoolean("retryable", false)
        val error = try {
            ClairveilProverHttpError(
                version = version,
                code = code,
                message = requiredString(json, "message"),
                retryable = retryable
            )
        } catch (cause: IllegalArgumentException) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, cause.message.orEmpty(), cause)
        }
        if (statusCode !in expectedStatuses(code)) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Prover error code ${code.wireValue} is not valid for HTTP $statusCode"
            )
        }
        return error
    }

    fun decodeRuntimeStatus(response: String): ClairveilProverRuntimeStatus {
        val json = StrictJson.parseObject(response, "prover runtime status")
        StrictJson.requireAllowedKeys(
            json = json,
            allowed = setOf(
                "version",
                "status",
                "service",
                "artifact_dir",
                "preflight_mode",
                "readiness_role",
                "auth_enabled",
                "routes",
                "circuits",
                "error"
            ),
            required = setOf("version", "status", "service"),
            label = "Prover runtime status"
        )
        return try {
            ClairveilProverRuntimeStatus(
                version = requiredString(json, "version"),
                status = requiredString(json, "status"),
                service = requiredString(json, "service"),
                artifactDir = json.optString("artifact_dir"),
                preflightMode = json.optString("preflight_mode"),
                readinessRole = json.optString("readiness_role"),
                authEnabled = json.optBoolean("auth_enabled", false),
                routes = json.optJSONArray("routes")?.stringSet("routes").orEmpty(),
                circuits = json.optJSONArray("circuits")?.stringSet("circuits").orEmpty(),
                error = json.optString("error")
            )
        } catch (cause: IllegalArgumentException) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, cause.message.orEmpty(), cause)
        }
    }

    fun decodeTransferProof(response: String): TransferProof {
        val json = strictProofEnvelope(
            response = response,
            label = "transfer prover response",
            expectedVersion = ClairveilProtocol.TRANSFER_PROVER_RESPONSE_VERSION
        )
        val proof = json.getJSONObject("proof")
        StrictJson.requireExactKeys(proof, setOf("version", "payload_hash", "proof_hex"), "Transfer prover proof")
        return TransferProof(
            responseVersion = requiredVersion(
                proof,
                ClairveilProtocol.TRANSFER_PROVER_RESPONSE_VERSION,
                "transfer prover proof"
            ),
            payloadHash = Bytes32.fromHex(requiredLowerHex(proof, "payload_hash", Bytes32.SIZE)),
            proofBytes = Hex.decode(requiredLowerHex(proof, "proof_hex", CanonicalBn254Proof.WIRE_SIZE))
        )
    }

    fun decodeWithdrawProof(response: String): WithdrawProof {
        val json = strictProofEnvelope(
            response = response,
            label = "withdraw prover response",
            expectedVersion = ClairveilProtocol.WITHDRAW_PROVER_RESPONSE_VERSION
        )
        val proof = json.getJSONObject("proof")
        StrictJson.requireExactKeys(proof, setOf("version", "payload_hash", "proof_hex"), "Withdraw prover proof")
        return WithdrawProof(
            responseVersion = requiredVersion(
                proof,
                ClairveilProtocol.WITHDRAW_PROVER_RESPONSE_VERSION,
                "withdraw prover proof"
            ),
            payloadHash = Bytes32.fromHex(requiredLowerHex(proof, "payload_hash", Bytes32.SIZE)),
            proofBytes = Hex.decode(requiredLowerHex(proof, "proof_hex", CanonicalBn254Proof.WIRE_SIZE))
        )
    }

    fun decodeBatchTransferProof(response: String): PreparedBatchTransferProof {
        val json = strictProofEnvelope(
            response = response,
            label = "batch transfer prover response",
            expectedVersion = ClairveilProtocol.BATCH_TRANSFER_PROVER_RESPONSE_VERSION
        )
        val proof = json.getJSONObject("proof")
        StrictJson.requireAllowedKeys(
            json = proof,
            allowed = setOf("version", "request_payload_hash", "proof", "circuit_set_id", "artifact_checksum"),
            required = setOf("version", "request_payload_hash", "proof"),
            label = "Batch transfer prover proof"
        )
        return PreparedBatchTransferProof(
            version = requiredVersion(
                proof,
                ClairveilProtocol.BATCH_TRANSFER_PROOF_VERSION,
                "batch transfer prover proof"
            ),
            requestPayloadHash = requiredLowerHex(proof, "request_payload_hash", Bytes32.SIZE),
            proofBytes = requiredCanonicalBase64(
                proof,
                "proof",
                PreparedBatchTransferProof.BATCH_TRANSFER_PROOF_SIZE
            ),
            circuitSetId = proof.optString("circuit_set_id", ""),
            artifactChecksum = proof.optString("artifact_checksum", "")
        )
    }

    private fun transferPayloadJson(payload: TransferPayload): JSONObject =
        PreparedTransferPayload.fromTransferPayload(payload).toJsonObject()

    private fun depositPayloadJson(request: DepositProverRequest): JSONObject =
        JSONObject()
            .put("version", request.requestVersion)
            .put("receiver_spend_pubkey_hex", Hex.encode(request.receiverSpendPubKey))
            .put("receiver_view_pubkey_hex", Hex.encode(request.receiverViewPubKey))
            .put("amount", request.amount.value.toString())
            .put("asset_id_hex", GoClairveilCompat.canonicalHex(GoClairveilCompat.assetIdField(request.assetId.value)))
            .put("randomness_hex", request.randomness.toHex())
            .put("note_commitment_hex", request.commitment.toHex())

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

    private fun requiredString(json: JSONObject, key: String): String {
        val value = json.optString(key, "")
        if (value.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Missing prover response field: $key")
        }
        return value
    }

    private fun requiredLowerHex(json: JSONObject, key: String, byteLength: Int): String {
        val value = requiredString(json, key)
        if (value.length != byteLength * 2 || value.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Prover response field $key must be exactly ${byteLength * 2} lowercase hex characters"
            )
        }
        return value
    }

    private fun expectedStatuses(code: ClairveilProverHttpErrorCode): Set<Int> = when (code) {
        ClairveilProverHttpErrorCode.INVALID_REQUEST -> setOf(400, 413, 415)
        ClairveilProverHttpErrorCode.METHOD_NOT_ALLOWED -> setOf(405)
        ClairveilProverHttpErrorCode.NOT_FOUND -> setOf(404)
        ClairveilProverHttpErrorCode.UNAUTHORIZED -> setOf(401)
        ClairveilProverHttpErrorCode.UNAVAILABLE -> setOf(503)
        ClairveilProverHttpErrorCode.PROOF_FAILED -> setOf(500)
        ClairveilProverHttpErrorCode.BUSY -> setOf(429)
    }

    private fun JSONArray.stringSet(label: String): Set<String> =
        (0 until length()).map { index ->
            optString(index).takeIf { it.isNotBlank() }
                ?: throw ClairveilException(
                    ClairveilErrorCode.MALFORMED_RESPONSE,
                    "Prover runtime status $label must contain only non-blank strings"
                )
        }.toSet()

    private fun validateVersion(version: String, label: String) {
        if (version != "v1") {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Unsupported $label version: ${version.ifBlank { "<missing>" }}"
            )
        }
    }

    private fun strictProofEnvelope(
        response: String,
        label: String,
        expectedVersion: String
    ): JSONObject {
        val json = StrictJson.parseObject(response, label)
        StrictJson.requireExactKeys(json, setOf("version", "proof"), label.replaceFirstChar(Char::uppercase))
        requiredVersion(json, expectedVersion, "$label envelope")
        if (json.optJSONObject("proof") == null) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Missing prover response field: proof")
        }
        return json
    }

    private fun requiredVersion(json: JSONObject, expected: String, label: String): String {
        val version = requiredString(json, "version")
        if (version != expected) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Unsupported $label version: $version"
            )
        }
        return version
    }

    private fun requiredCanonicalBase64(json: JSONObject, key: String, byteLength: Int): ByteArray {
        val encoded = requiredString(json, key)
        val decoded = try {
            Base64.decode(encoded)
        } catch (cause: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Prover response field $key must be canonical base64",
                cause
            )
        }
        val canonical = String(Base64.encode(decoded), Charsets.US_ASCII)
        if (canonical != encoded || decoded.size != byteLength) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Prover response field $key must be canonical base64 for exactly $byteLength bytes"
            )
        }
        return decoded
    }

    private fun MerklePath.helpers(): List<Int> =
        pathHelper.takeIf { it.isNotEmpty() }
            ?: List(siblings.size) { depth -> ((leafIndex ushr depth) and 1L).toInt() }
}
