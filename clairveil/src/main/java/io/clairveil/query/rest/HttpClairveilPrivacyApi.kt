package io.clairveil.query.rest

import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.merkle.TreeState
import io.clairveil.core.query.AssetRegistryEntry
import io.clairveil.core.query.AssetRegistryLookup
import io.clairveil.core.query.CircuitConfig
import io.clairveil.core.query.CircuitIdentity
import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.query.CommitmentInfo
import io.clairveil.core.query.CommitmentPathAtRoot
import io.clairveil.core.query.CommitmentPathsAtRoot
import io.clairveil.core.query.DisclosureConfig
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.query.ReserveState
import io.clairveil.core.runtime.AuditConfigurationV2
import io.clairveil.core.runtime.AuditKeyQueryV2
import io.clairveil.core.runtime.AuditKeyScheduleV2
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanPageV2
import io.clairveil.core.types.Bytes32
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.PrivacyChainReport
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.URLEncoder

public class HttpClairveilPrivacyApi(
    private val config: PrivacyRestConfig,
    private val timeoutMillis: Long = 30_000,
    private val transport: PrivacyHttpTransport = JavaNetPrivacyHttpTransport()
) : ClairveilPrivacyReadApi {
    private val base = config.restEndpoint.trimEnd('/')
    private val auditRuntime = HttpAuditRuntimeQueries(base, timeoutMillis, transport)

    override suspend fun getAuditConfigurationV2(stateHeight: Long?): AuditConfigurationV2 = auditRuntime.configuration(stateHeight)
    override suspend fun getAuditKeyScheduleV2(stateHeight: Long?): AuditKeyScheduleV2 = auditRuntime.schedule(stateHeight)
    override suspend fun getAuditKeyV2(epoch: BigInteger, stateHeight: Long?): AuditKeyQueryV2 = auditRuntime.key(epoch, stateHeight)

    override suspend fun getObservedChainId(): String? =
        JSONObject(transport.get("$base/cosmos/base/tendermint/v1beta1/node_info", timeoutMillis))
            .optJSONObject("default_node_info")?.optString("network")?.takeIf(String::isNotBlank)

    override suspend fun getTreeStateAtHeight(stateHeight: Long): TreeState =
        parseTreeState(transport.getAtHeight("$base/clairveil/privacy/v1/tree_state", stateHeight, timeoutMillis))

    override suspend fun getChainReport(): PrivacyChainReport {
        val tree = optionalQuery { parseTreeState(transport.get("$base/clairveil/privacy/v1/tree_state", timeoutMillis)) }
        val audit = optionalQuery { transport.get("$base/clairveil/privacy/v2/audit/configuration", timeoutMillis) }
        val disclosure = optionalQuery { transport.get("$base/clairveil/privacy/v1/disclosure_config", timeoutMillis) }
        val circuit = optionalQuery { transport.get("$base/clairveil/privacy/v1/circuit_config", timeoutMillis) }
        val nodeInfo = optionalQuery { transport.get("$base/cosmos/base/tendermint/v1beta1/node_info", timeoutMillis) }
        return PrivacyChainReport(
            chainId = config.chainId,
            treeState = tree,
            auditConfigJson = audit,
            disclosureConfigJson = disclosure,
            circuitConfigJson = circuit,
            nodeInfoJson = nodeInfo
        )
    }

    override suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo {
        val response = transport.get("$base/clairveil/privacy/v1/commitment/${commitment.toHex()}", timeoutMillis)
        return parseCommitmentInfo(response)
    }

    override suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> {
        return queryNullifiers(nullifiers, null)
    }

    override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
        require(stateHeight > 0)
        return queryNullifiers(nullifiers, stateHeight)
    }

    private suspend fun queryNullifiers(nullifiers: List<Bytes32>, height: Long?): List<NullifierStatus> {
        val unique = nullifiers.distinct()
        if (unique.isEmpty()) return emptyList()
        return unique.chunked(NULLIFIER_BATCH_LIMIT).flatMap { chunk ->
            val body = JSONObject()
                .put("nullifiers", JSONArray(chunk.map { it.toHex() }))
                .toString()
            val url = "$base/clairveil/privacy/v1/nullifiers"
            val response = if (height == null) {
                transport.postJson(url, body, timeoutMillis)
            } else {
                transport.postJsonAtHeight(url, body, height, timeoutMillis)
            }
            HttpV2NullifierDecoder.decode(response, chunk)
        }
    }

    override suspend fun getMerklePath(commitment: Bytes32): MerklePath {
        val response = transport.get("$base/clairveil/privacy/v1/merkle_path/${commitment.toHex()}", timeoutMillis)
        val leafIndex = optionalQuery {
            getCommitmentInfo(commitment).leafIndex
        }
        return parseMerklePath(response, leafIndex)
    }

    override suspend fun getDisclosureConfig(): DisclosureConfig {
        val response = transport.get("$base/clairveil/privacy/v1/disclosure_config", timeoutMillis)
        return parseDisclosureConfig(response)
    }

    override suspend fun getCircuitConfig(): CircuitConfig {
        val response = transport.get("$base/clairveil/privacy/v1/circuit_config", timeoutMillis)
        return parseCircuitConfig(response)
    }

    override suspend fun getReserve(denom: String): ReserveState {
        if (denom.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.INVALID_AMOUNT, "Reserve denom must not be blank")
        }
        val response = transport.get("$base/clairveil/privacy/v1/reserve/${urlEncode(denom)}", timeoutMillis)
        return parseReserveState(response, denom)
    }

    override suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup {
        if (canonicalDenom.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.INVALID_AMOUNT, "Asset denom must not be blank")
        }
        val response = transport.get("$base/clairveil/privacy/v1/assets/by_denom/${urlEncode(canonicalDenom)}", timeoutMillis)
        return parseAssetRegistryLookup(response, canonicalDenom = canonicalDenom)
    }

    override suspend fun getAssetById(assetId: Bytes32): AssetRegistryLookup {
        val response = transport.get("$base/clairveil/privacy/v1/assets/by_id/${assetId.toHex()}", timeoutMillis)
        return parseAssetRegistryLookup(response, expectedAssetId = assetId)
    }

    override suspend fun getCommitmentPathsAtRoot(
        commitments: List<Bytes32>,
        root: Bytes32,
        snapshotHeight: Long,
        stateHeight: Long?
    ): CommitmentPathsAtRoot {
        require(snapshotHeight >= 0 && (stateHeight == null || stateHeight > 0))
        require(commitments.size in 1..16 && commitments.distinct().size == commitments.size)
        val body = JSONObject()
            .put("commitment_hexes", JSONArray(commitments.map { it.toHex() }))
            .put("root_hex", root.toHex())
            .put("snapshot_height", snapshotHeight)
        val url = "$base/clairveil/privacy/v1/commitment_paths_at_root"
        val response = if (stateHeight == null) {
            transport.postJson(url, body.toString(), timeoutMillis)
        } else {
            transport.postJsonAtHeight(url, body.toString(), stateHeight, timeoutMillis)
        }
        return parseCommitmentPathsAtRoot(response)
    }

    override suspend fun getPrivacyScan(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 {
        return queryPrivacyScan(cursor, null)
    }

    override suspend fun getPrivacyScanAtHeight(cursor: PrivacyScanCursorV1, stateHeight: Long): PrivacyScanPageV2 {
        require(stateHeight > 0 && cursor.chainId == config.chainId && cursor.height <= stateHeight)
        return queryPrivacyScan(cursor, stateHeight)
    }

    private suspend fun queryPrivacyScan(cursor: PrivacyScanCursorV1, height: Long?): PrivacyScanPageV2 {
        val after = JSONObject()
            .put("height", cursor.height)
            .put("global_sequence", cursor.globalSequence)
            .put("output_index", cursor.outputIndex)
        val body = JSONObject()
            .put("after", after)
        cursor.outputLimit?.takeIf { it > 0 }?.let { body.put("output_limit", it) }
        cursor.eventLimit?.takeIf { it > 0 }?.let { body.put("event_limit", it) }
        cursor.maxEncodedBytes?.takeIf { it > 0 }?.let { body.put("max_encoded_bytes", it) }
        if (cursor.eventTypes.isNotEmpty()) {
            body.put("event_types", JSONArray(cursor.eventTypes))
        }
        val url = "$base/clairveil/privacy/v1/privacy_scan"
        val response = if (height == null) {
            transport.postJson(url, body.toString(), timeoutMillis)
        } else {
            transport.postJsonAtHeight(url, body.toString(), height, timeoutMillis)
        }
        return HttpV2ScanDecoder.decode(response, cursor)
    }

    private inline fun <T> optionalQuery(block: () -> T): T? =
        try { block() } catch (error: java.util.concurrent.CancellationException) { throw error } catch (_: Exception) { null }

    private fun parseTreeState(response: String): TreeState {
        val json = JSONObject(response)
        val state = json.optJSONObject("tree_state") ?: json.optJSONObject("state") ?: json
        return TreeState(
            root = parseFieldElement(state.optString("root", state.optString("root_hash"))),
            height = state.optString("height", "0").toLongOrNull().orZero(),
            size = state.optString("size", state.optString("leaf_count", "0")).toLong(),
            depth = state.optString("depth", "0").toIntOrNull() ?: 0,
            initialized = state.optBoolean("initialized", state.optString("leaf_count", "0").toLongOrNull().orZero() > 0),
            maxLeaves = state.optString("max_leaves", "0").toLongOrNull().orZero(),
            remainingLeaves = state.optString("remaining_leaves", "0").toLongOrNull().orZero()
        )
    }

    private fun parseCommitmentInfo(response: String): CommitmentInfo {
        val json = JSONObject(response)
        val info = json.optJSONObject("commitment") ?: json.optJSONObject("commitment_info") ?: json.optJSONObject("info") ?: json
        return CommitmentInfo(
            found = info.optBooleanCompat("found", "exists") ?: info.has("leaf_index") || info.has("leafIndex"),
            leafIndex = info.optLongCompat("leaf_index", "leafIndex")
        )
    }

    private fun parseDisclosureConfig(response: String): DisclosureConfig {
        val json = JSONObject(response)
        val configJson = json.optJSONObject("disclosure_config") ?: json.optJSONObject("config") ?: json
        return DisclosureConfig(
            payloadVersion = configJson.optStringAny("payload_version", "payloadVersion", "version")
                .ifBlank { "v4" },
            auditDisclosureRequired = configJson.optBooleanCompat(
                "audit_disclosure_required",
                "auditDisclosureRequired"
            ) ?: true,
            supportedUserPolicies = parseStringList(
                configJson.optJSONArray("supported_user_policies")
                    ?: configJson.optJSONArray("supportedUserPolicies")
                    ?: configJson.optJSONArray("user_policies")
            ),
            supportedUserModes = parseStringList(
                configJson.optJSONArray("supported_user_modes")
                    ?: configJson.optJSONArray("supportedUserModes")
                    ?: configJson.optJSONArray("user_modes")
            )
        )
    }

    private fun parseCircuitConfig(response: String): CircuitConfig {
        val json = JSONObject(response)
        val configJson = json.optJSONObject("circuit_config") ?: json.optJSONObject("config") ?: json
        val artifactArray = configJson.optJSONArray("artifacts") ?: JSONArray()
        return CircuitConfig(
            schemaVersion = configJson.optStringAny("schema_version", "schemaVersion").ifBlank { "v1" },
            activeSetId = configJson.optStringAny("active_set_id", "activeSetId"),
            curve = configJson.optStringAny("curve"),
            manifestFile = configJson.optStringAny("manifest_file", "manifestFile"),
            manifestAvailable = configJson.optBooleanCompat("manifest_available", "manifestAvailable") ?: false,
            checksumSource = configJson.optStringAny("checksum_source", "checksumSource"),
            generatedAt = configJson.optStringAny("generated_at", "generatedAt"),
            artifacts = List(artifactArray.length()) { index ->
                val item = artifactArray.getJSONObject(index)
                io.clairveil.core.query.CircuitArtifact(
                    circuitId = item.optStringAny("circuit_id", "circuitId"),
                    artifactType = item.optStringAny("artifact_type", "artifactType", "type"),
                    filename = item.optStringAny("filename", "file_name", "fileName"),
                    checksumEnv = item.optStringAny("checksum_env", "checksumEnv"),
                    sha256 = item.optStringAny("sha256", "sha256_hex", "sha256Hex")
                )
            },
            circuitSetIdentity = parseCircuitSetIdentity(
                configJson.optJSONObject("circuit_set_identity")
                    ?: configJson.optJSONObject("circuitSetIdentity")
            )
        )
    }

    private fun parseCircuitSetIdentity(json: JSONObject?): CircuitSetIdentity? {
        if (json == null) return null
        val circuits = json.optJSONArray("circuits") ?: JSONArray()
        return CircuitSetIdentity(
            schemaVersion = json.optStringAny("schema_version", "schemaVersion"),
            circuitSetId = json.optStringAny("circuit_set_id", "circuitSetId"),
            curve = json.optStringAny("curve"),
            circuits = List(circuits.length()) { index ->
                val item = circuits.getJSONObject(index)
                CircuitIdentity(
                    circuitId = item.optStringAny("circuit_id", "circuitId"),
                    verifyingKeySha256 = item.optStringAny("verifying_key_sha256", "verifyingKeySha256"),
                    publicInputSchemaSha256 = item.optStringAny(
                        "public_input_schema_sha256",
                        "publicInputSchemaSha256"
                    )
                )
            }
        )
    }

    private fun parseAssetRegistryLookup(
        response: String,
        canonicalDenom: String? = null,
        expectedAssetId: Bytes32? = null
    ): AssetRegistryLookup {
        val json = JSONObject(response)
        val assetJson = json.optJSONObject("asset")
            ?: json.optJSONObject("entry")
            ?: json
        val denom = assetJson.optStringAny("canonical_denom", "canonicalDenom", "denom")
            .ifBlank { canonicalDenom.orEmpty() }
        val assetId = assetJson.optBytes32Any("asset_id", "assetId", "asset_id_hex", "assetIdHex")
            .takeIf { it.isNotEmpty() }
            ?.let { Bytes32.from(it) }
            ?: expectedAssetId
            ?: parseFieldElement(assetJson.optStringAny("asset_id_hex", "assetIdHex"))
        return AssetRegistryLookup(
            asset = AssetRegistryEntry(
                canonicalDenom = denom,
                assetId = assetId
            ),
            mappingVersion = json.optStringAny("mapping_version", "mappingVersion")
        )
    }

    private fun parseCommitmentPathsAtRoot(response: String): CommitmentPathsAtRoot {
        val json = JSONObject(response)
        val paths = json.optJSONArray("paths") ?: JSONArray()
        val root = parseFieldElement(json.optStringAny("root_hex", "rootHex", "root"))
        return CommitmentPathsAtRoot(
            root = root,
            snapshotHeight = json.optLongCompat("snapshot_height", "snapshotHeight") ?: 0L,
            leafCount = json.optLongCompat("leaf_count", "leafCount") ?: 0L,
            paths = List(paths.length()) { index ->
                val item = paths.getJSONObject(index)
                CommitmentPathAtRoot(
                    commitment = parseFieldElement(item.optStringAny("commitment_hex", "commitmentHex", "commitment")),
                    leafIndex = item.optLongCompat("leaf_index", "leafIndex") ?: 0L,
                    siblings = parseMerkleSiblingArray(item.optJSONArray("path")),
                    pathHelper = parseIntArray(item.optJSONArray("path_helper") ?: item.optJSONArray("pathHelper"))
                )
            }
        )
    }

    private fun parseReserveState(response: String, requestedDenom: String): ReserveState {
        val json = JSONObject(response)
        val state = json.optJSONObject("reserve") ?: json.optJSONObject("reserve_state") ?: json.optJSONObject("state") ?: json
        return ReserveState(
            denom = state.optStringAny("denom").ifBlank { requestedDenom },
            moduleBalance = state.optStringAny("module_balance", "moduleBalance"),
            totalDeposited = state.optStringAny("total_deposited", "totalDeposited"),
            totalWithdrawn = state.optStringAny("total_withdrawn", "totalWithdrawn"),
            expectedModuleBalance = state.optStringAny("expected_module_balance", "expectedModuleBalance"),
            invariantHolds = state.optBooleanCompat("invariant_holds", "invariantHolds") ?: false
        )
    }

    private fun parseMerklePath(response: String, leafIndex: Long? = null): MerklePath {
        val json = JSONObject(response)
        val path = json.optJSONObject("merkle_path") ?: json.optJSONObject("path") ?: json
        val siblings = parseMerkleSiblingArray(path.optJSONArray("siblings") ?: path.optJSONArray("aunts") ?: path.optJSONArray("path"))
        return MerklePath(
            root = parseFieldElement(path.optString("root", path.optString("root_hash"))),
            siblings = siblings,
            leafIndex = leafIndex ?: path.optString("leaf_index", path.optString("index", "0")).toLong(),
            pathHelper = parseIntArray(path.optJSONArray("path_helper") ?: path.optJSONArray("merkle_path_helper"))
        )
    }

    private fun parseBytes32Array(array: JSONArray?): List<Bytes32> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> parseFieldElement(array.getString(index)) }
    }

    private fun parseBytes32JsonArray(array: JSONArray?): List<Bytes32> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> Bytes32.from(decodeJsonBytes32(array.getString(index))) }
    }

    private fun parseMerkleSiblingArray(array: JSONArray?): List<Bytes32> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> parseMerkleSibling(array.getString(index)) }
    }

    private fun parseMerkleSibling(value: String): Bytes32 {
        return parseFieldElement(value)
    }

    private fun parseFieldElement(value: String): Bytes32 {
        val clean = value.trim().removePrefix("0x").removePrefix("0X")
        if (clean.isBlank()) return Bytes32.from(ByteArray(Bytes32.SIZE))
        return Bytes32.fromHex(clean.padStart(Bytes32.SIZE * 2, '0'))
    }

    private fun parseIntArray(array: JSONArray?): List<Int> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> array.getInt(index) }
    }

    private fun parseStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> array.getString(index) }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun JSONObject.optStringAny(vararg keys: String): String {
        for (key in keys) {
            val value = optString(key, "")
            if (value.isNotBlank()) return value
        }
        return ""
    }

    private fun JSONObject.optLongCompat(vararg keys: String): Long? {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val raw = optString(key, "").takeIf { it.isNotBlank() }
            if (raw != null) return raw.toLongOrNull()
            return optLong(key)
        }
        return null
    }

    private fun JSONObject.optBooleanCompat(vararg keys: String): Boolean? {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            return optBoolean(key)
        }
        return null
    }

    private fun JSONObject.optStrictBooleanCompat(vararg keys: String): Boolean? {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            return when (val value = opt(key)) {
                is Boolean -> value
                is String -> when (value.trim().lowercase()) {
                    "true" -> true
                    "false" -> false
                    else -> null
                }
                else -> null
            }
        }
        return null
    }

    private fun JSONObject.optBytesAny(vararg keys: String): ByteArray {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val value = optString(key, "")
            if (value.isBlank()) continue
            return decodeJsonBytes(value, preferHex = key.contains("hex", ignoreCase = true))
        }
        return ByteArray(0)
    }

    private fun JSONObject.optBytes32Any(vararg keys: String): ByteArray {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val value = optString(key, "")
            if (value.isBlank()) continue
            return decodeJsonBytes32(value, preferHex = key.contains("hex", ignoreCase = true))
        }
        return ByteArray(0)
    }

    private fun decodeJsonBytes(value: String, preferHex: Boolean = false): ByteArray {
        val clean = value.trim()
        if (clean.isBlank()) return ByteArray(0)
        val hex = clean.removePrefix("0x").removePrefix("0X")
        val looksHex = hex.length % 2 == 0 && hex.all { it.digitToIntOrNull(16) != null }
        if (clean.startsWith("0x", ignoreCase = true) || (preferHex && looksHex)) {
            return Hex.decode(clean)
        }
        return runCatching { Base64.decode(clean) }
            .getOrElse {
                if (looksHex) Hex.decode(clean) else throw it
            }
    }

    private fun decodeJsonBytes32(value: String, preferHex: Boolean = false): ByteArray {
        val clean = value.trim()
        val hex = clean.removePrefix("0x").removePrefix("0X")
        val looksCanonicalHex = hex.length == Bytes32.SIZE * 2 && hex.all { it.digitToIntOrNull(16) != null }
        if (clean.startsWith("0x", ignoreCase = true) || preferHex || looksCanonicalHex) {
            return Hex.decode(clean)
        }
        return Base64.decode(clean)
    }

    private companion object {
        const val NULLIFIER_BATCH_LIMIT = 1_000
    }
}
