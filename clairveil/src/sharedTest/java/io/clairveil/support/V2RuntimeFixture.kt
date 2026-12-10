package io.clairveil.support

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.query.CircuitIdentity
import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.types.Bytes32
import io.clairveil.query.rest.HttpClairveilPrivacyApi
import io.clairveil.query.rest.PrivacyHttpTransport
import io.clairveil.query.rest.PrivacyRestConfig
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.util.concurrent.CopyOnWriteArrayList

internal class V2RuntimeFixture(
    identityOverride: JSONObject? = null,
    private val resource: (String) -> JSONObject = { name ->
        JSONObject(requireNotNull(V2RuntimeFixture::class.java.getResourceAsStream("/conformance/$name")).bufferedReader().use { it.readText() })
    }
) : PrivacyHttpTransport {
    val json = resource("privacy_runtime_v2_go_v0_6_1.json")
    val chain = json.getString("chain_id")
    val identityJson = identityOverride ?: json.getJSONObject("identity")
    val identity = CircuitSetIdentity(
        "v1",
        identityJson.getString("circuit_set_id"),
        "BN254",
        identityJson.getJSONArray("circuits").let { circuits ->
            List(circuits.length()) { circuits.getJSONObject(it).let { c -> CircuitIdentity(c.getString("circuit_id"), c.getString("verifying_key_sha256"), c.getString("public_input_schema_sha256")) } }
        }
    )
    val trust = V2RuntimeTrust(chain, Bytes32.fromHex(json.getString("network_nonce")), 1, identity)
    var recordIndex = 0
    var configuration = JSONObject(json.getJSONObject("configuration").toString()).also {
        if (identityOverride != null) it.put("circuit_identity", org.bouncycastle.util.encoders.Base64.toBase64String(io.clairveil.core.runtime.AuditCircuitIdentity.encode(identity)))
    }.toString()
    var scheduleOverride: String? = null
    var keyOverride: String? = null
    var observedChain = chain
    var blockResponse: ((String) -> String)? = null
    var manifestAvailable = true
    var failNullifiers: Exception? = null
    var spent = emptySet<String>()
    var nullifierResponse: String? = null
    var scanOverride: String? = null
    var scanIndex = 0
    val calls = CopyOnWriteArrayList<Triple<String, Long?, String?>>()
    val api = HttpClairveilPrivacyApi(PrivacyRestConfig("https://query.example.invalid", chain), transport = this)
    val material by lazy {
        val note = V2NoteCodec.decode(Hex.decode(resource("privacy_fixed_v2_go_v0_6_1.json").getJSONArray("vectors").getJSONObject(1).getString("note_hex")))
        ClairveilCore().derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { it.toByte() })).copy(
            shieldedAddress = note.recipient,
            viewKey = SecretBytes32.from(V2Encoding.field(BigInteger.valueOf(19)))
        )
    }

    fun record(index: Int = recordIndex): JSONObject = json.getJSONArray("records").getJSONObject(index)
    fun page(index: Int): JSONObject = JSONObject(json.getJSONArray("scan_pages").getJSONObject(index).toString())
    fun emptyPage(cursor: PrivacyScanCursorV1): String = JSONObject().put("summaries", JSONArray()).put("outputs", JSONArray())
        .put("scan_schema_version", "privacy-scan-v2").put("has_more", false).put("next_cursor", JSONObject().put("height", cursor.height).put("global_sequence", cursor.globalSequence).put("output_index", cursor.outputIndex)).toString()

    override suspend fun get(url: String, timeoutMillis: Long): String = read(url, null)
    override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String = read(url, height)
    private fun read(url: String, height: Long?): String {
        calls += Triple(url, height, null)
        return when {
            "/blocks/" in url -> blockResponse?.invoke(url.substringAfterLast('/')) ?: throw io.clairveil.query.rest.PrivacyHttpException(404)
            url.endsWith("/node_info") -> JSONObject().put("default_node_info", JSONObject().put("network", observedChain)).toString()
            url.endsWith("/configuration") -> configuration
            url.endsWith("/key_schedule") -> scheduleOverride ?: record().getJSONObject("schedule").toString()
            url.contains("/keys/") -> keyOverride ?: record().getJSONObject("response").toString()
            url.endsWith("/circuit_config") -> JSONObject().put("schema_version", "v1").put("active_set_id", identity.circuitSetId).put("curve", "BN254")
                .put("manifest_available", manifestAvailable).put("circuit_set_identity", identityJson).toString()
            url.endsWith("/disclosure_config") -> JSONObject().put("payload_version", "privacy-fixed-v2").put("audit_disclosure_required", true).toString()
            else -> error("Unexpected route: $url")
        }
    }
    override suspend fun postJson(url: String, body: String, timeoutMillis: Long): String = error("V2 must not use unbound POST")
    override suspend fun postJsonAtHeight(url: String, body: String, height: Long, timeoutMillis: Long): String {
        calls += Triple(url, height, body)
        require(height == 20L)
        return when {
            url.endsWith("/privacy_scan") -> scanOverride ?: page(scanIndex++).toString()
            url.endsWith("/nullifiers") -> {
                failNullifiers?.let { throw it }
                nullifierResponse ?: JSONObject().put(
                    "statuses",
                    JSONArray(
                        JSONObject(body).getJSONArray("nullifiers").let { array ->
                            List(array.length()) { array.getString(it).let { n -> JSONObject().put("nullifier", n).put("used", n in spent) } }
                        }
                    )
                ).toString()
            }
            else -> error("Unexpected route: $url")
        }
    }
}
