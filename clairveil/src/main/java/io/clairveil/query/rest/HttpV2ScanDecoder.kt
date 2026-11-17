package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanOutputV2
import io.clairveil.core.scan.PrivacyScanPageV2
import io.clairveil.core.scan.PrivacyScanSummaryV2
import io.clairveil.core.scan.validateAfter
import io.clairveil.core.types.Bytes32
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

/** Exact protobuf-JSON V2 boundary. Never uses legacy hex/base64 or numeric fallback heuristics. */
internal object HttpV2ScanDecoder {
    fun decode(raw: String, after: PrivacyScanCursorV1): PrivacyScanPageV2 = try {
        require(raw.length <= 16 * 1024 * 1024) { "Scan response exceeds decoder limit" }
        val json = JSONObject(raw)
        val cursor = json.getJSONObject("next_cursor")
        PrivacyScanPageV2(
            summaries = array(json, "summaries").objects().map(::summary),
            outputs = array(json, "outputs").objects().map(::output),
            nextCursor = after.copy(height = long(cursor, "height"), globalSequence = long(cursor, "global_sequence"), outputIndex = int(cursor, "output_index")),
            hasMore = bool(json, "has_more"), outputLimit = int(json, "output_limit"), eventLimit = int(json, "event_limit"),
            maxEncodedBytes = long(json, "max_encoded_bytes"), scannedEventCount = int(json, "scanned_event_count"), encodedBytes = long(json, "encoded_bytes"),
            scanSchemaVersion = text(json, "scan_schema_version")
        ).validateAfter(after, format = ClairveilNoteFormat.AUDIT_V2)
    } catch (error: Exception) {
        throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid V2 privacy scan response", error)
    }

    private fun summary(j: JSONObject): PrivacyScanSummaryV2 = PrivacyScanSummaryV2(
        globalSequence = long(j, "global_sequence"), height = long(j, "height"), txHash = bytes(j, "tx_hash"), eventType = text(j, "event_type"),
        nullifiers = array(j, "nullifiers").let { list -> List(list.length()) { Bytes32.from(binary(list.get(it))) } },
        outputCount = int(j, "output_count"), circuitSetId = text(j, "circuit_set_id"), payloadVersion = text(j, "payload_version"),
        scanSchemaVersion = text(j, "scan_schema_version"), auditKeyId = text(j, "audit_key_id"), auditTargetPubKey = bytes(j, "audit_target_pubkey"),
        effectId = bytes(j, "effect_id"), auditEpoch = uint(j, "audit_key_epoch", 64)
    )

    private fun output(j: JSONObject): PrivacyScanOutputV2 = PrivacyScanOutputV2(
        globalSequence = long(j, "global_sequence"), height = long(j, "height"), outputIndex = int(j, "output_index"),
        effectId = bytes(j, "effect_id"), commitment = Bytes32.from(bytes(j, "commitment")), ciphertext = bytes(j, "ciphertext"),
        encryptedNote = bytes(j, "encrypted_note"), viewTag = bytes(j, "view_tag"), leafIndex = long(j, "leaf_index"), leafIndexFound = bool(j, "leaf_index_found"),
        userPrivacyPolicy = int(j, "user_privacy_policy"), userDisclosureMode = text(j, "user_disclosure_mode"),
        userDisclosureDigest = bytes(j, "user_disclosure_digest"), userDisclosureTargetPubKey = bytes(j, "user_disclosure_target_pubkey"),
        userDisclosurePayload = bytes(j, "user_disclosure_payload"), fullDisclosureDigest = bytes(j, "full_disclosure_digest"),
        auditDisclosurePayload = bytes(j, "audit_disclosure_payload"), selfViewDisclosurePayload = bytes(j, "self_view_disclosure_payload"),
        circuitSetId = text(j, "circuit_set_id"), payloadVersion = text(j, "payload_version"), scanSchemaVersion = text(j, "scan_schema_version"),
        auditKeyId = text(j, "audit_key_id"), auditTargetPubKey = bytes(j, "audit_target_pubkey"), txHash = bytes(j, "tx_hash"), eventType = text(j, "event_type"),
        auditEpoch = uint(j, "audit_key_epoch", 64)
    )

    private fun uint(json: JSONObject, name: String, bits: Int): BigInteger {
        val raw = json.opt(name) ?: return BigInteger.ZERO
        require(raw is String || raw is Number)
        val value = raw.toString()
        require(value.matches(Regex("0|[1-9][0-9]*")))
        return BigInteger(value).also { require(it.bitLength() <= bits) }
    }
    private fun long(j: JSONObject, name: String): Long = uint(j, name, 63).toLong()
    private fun int(j: JSONObject, name: String): Int = uint(j, name, 31).toInt()
    private fun text(j: JSONObject, name: String): String = j.opt(name)?.let { require(it is String); it } as? String ?: ""
    private fun bool(j: JSONObject, name: String): Boolean = j.opt(name)?.let { require(it is Boolean); it } as? Boolean ?: false
    private fun array(j: JSONObject, name: String): JSONArray = if (j.isNull(name)) JSONArray() else j.get(name).let { require(it is JSONArray); it }
    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
    private fun bytes(j: JSONObject, name: String): ByteArray = if (j.isNull(name)) ByteArray(0) else binary(j.get(name))
    private fun binary(value: Any): ByteArray {
        require(value is String)
        val decoded = Base64.decode(value)
        require(Base64.toBase64String(decoded) == value) { "Noncanonical protobuf base64" }
        return decoded
    }
}
