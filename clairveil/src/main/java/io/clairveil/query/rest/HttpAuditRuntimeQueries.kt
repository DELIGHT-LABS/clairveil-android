package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.runtime.AuditConfigurationV2
import io.clairveil.core.runtime.AuditKeyQueryV2
import io.clairveil.core.runtime.AuditKeyScheduleV2
import io.clairveil.core.types.Bytes32
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import java.math.BigInteger

internal class HttpAuditRuntimeQueries(private val base: String, private val timeout: Long, private val transport: PrivacyHttpTransport) {
    suspend fun configuration(height: Long?): AuditConfigurationV2 = parse(get("configuration", height)) { json ->
        AuditConfigurationV2(
            Bytes32.from(bytes(json, "network_nonce", 32)),
            height(json, "initial_height"),
            bytes(json, "circuit_identity", 8192),
            height(json, "state_height")
        )
    }.also { requireHeight(height, it.stateHeight) }

    suspend fun schedule(height: Long?): AuditKeyScheduleV2 = parse(get("key_schedule", height)) { json ->
        AuditKeyScheduleV2(
            uint(json, "active_epoch"),
            height(json, "next_activation_height", true),
            uint(json, "next_epoch", true),
            json.opt("halted")?.let { require(it is Boolean); it } as? Boolean ?: false,
            height(json, "state_height")
        )
    }.also { requireHeight(height, it.stateHeight) }

    suspend fun key(epoch: BigInteger, height: Long?): AuditKeyQueryV2 {
        require(epoch.signum() > 0 && epoch.bitLength() <= 64)
        return parse(get("keys/" + epoch.toString(), height)) { json ->
            AuditKeyQueryV2(bytes(json, "record", 261), bytes(json, "store_key", 9), height(json, "state_height"))
        }.also { requireHeight(height, it.stateHeight) }
    }

    private suspend fun get(path: String, height: Long?): String {
        val url = base + "/clairveil/privacy/v2/audit/" + path
        return if (height == null) {
            transport.get(url, timeout)
        } else {
            require(height > 0)
            transport.getAtHeight(url, height, timeout)
        }
    }

    private fun requireHeight(requested: Long?, actual: Long) {
        if (requested != null && requested != actual) throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Audit query ignored the requested snapshot height")
    }

    private fun uint(json: JSONObject, name: String, zeroDefault: Boolean = false): BigInteger {
        val raw = json.opt(name) ?: if (zeroDefault) return BigInteger.ZERO else error("Missing " + name)
        require(raw is String || raw is Number)
        val text = raw.toString()
        require(text.matches(Regex("0|[1-9][0-9]*"))) { "Noncanonical unsigned integer" }
        return BigInteger(text).also { require(it.bitLength() <= 64) }
    }

    private fun height(json: JSONObject, name: String, zeroDefault: Boolean = false): Long = uint(json, name, zeroDefault)
        .also { require(it.bitLength() <= 63) }.toLong()

    private fun bytes(json: JSONObject, name: String, max: Int): ByteArray {
        val raw = json.get(name) as? String ?: error("Missing binary " + name)
        require(raw.length <= ((max + 2) / 3) * 4)
        val bytes = Base64.decode(raw)
        require(bytes.size <= max && Base64.toBase64String(bytes) == raw) { "Noncanonical protobuf base64" }
        return bytes
    }

    private fun <T> parse(raw: String, block: (JSONObject) -> T): T = try {
        require(raw.length <= 32768)
        block(JSONObject(raw))
    } catch (error: Exception) {
        throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid V2 audit runtime response", error)
    }
}
