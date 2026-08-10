package io.clairveil.cosmos

import io.clairveil.core.AssetRegistryEntry
import io.clairveil.core.AssetRegistryLookup
import io.clairveil.core.AuditConfig
import io.clairveil.core.Bytes32
import io.clairveil.core.CircuitConfig
import io.clairveil.core.CircuitIdentity
import io.clairveil.core.CircuitSetIdentity
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.CommitmentInfo
import io.clairveil.core.CommitmentPathAtRoot
import io.clairveil.core.CommitmentPathsAtRoot
import io.clairveil.core.DisclosureConfig
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.NullifierStatus
import io.clairveil.core.NullifierUsage
import io.clairveil.core.PreparedDisclosure
import io.clairveil.core.PrivacyScanCursorV1
import io.clairveil.core.PrivacyScanOutputV2
import io.clairveil.core.PrivacyScanPageV2
import io.clairveil.core.PrivacyScanSummaryV2
import io.clairveil.core.ReserveState
import io.clairveil.core.ScanCursor
import io.clairveil.core.ScanEvent
import io.clairveil.core.ScanEventsPage
import io.clairveil.core.ScanOutput
import io.clairveil.core.ScanPage
import io.clairveil.core.TreeState
import io.clairveil.core.UserDisclosureMode
import io.clairveil.core.validateAfter
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CancellationException

public interface ClairveilCosmosApi {
    public suspend fun getChainReport(): CosmosChainReport
    public suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage
    public suspend fun getScanEvents(cursor: CosmosScanCursor): ScanEventsPage =
        unsupportedQuery("scan_events")
    public suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo =
        unsupportedQuery("commitment")
    public suspend fun isNullifierUsed(nullifier: Bytes32): Boolean
    public suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> =
        unsupportedQuery("nullifiers")
    public suspend fun getMerklePath(commitment: Bytes32): MerklePath
    public suspend fun getAuditConfig(): AuditConfig =
        unsupportedQuery("audit_config")
    public suspend fun getDisclosureConfig(): DisclosureConfig =
        unsupportedQuery("disclosure_config")
    public suspend fun getCircuitConfig(): CircuitConfig =
        unsupportedQuery("circuit_config")
    public suspend fun getReserve(denom: String): ReserveState =
        unsupportedQuery("reserve")
    public suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup =
        unsupportedQuery("asset_by_denom")
    public suspend fun getAssetById(assetId: Bytes32): AssetRegistryLookup =
        unsupportedQuery("asset_by_id")
    public suspend fun getCommitmentPathsAtRoot(
        commitments: List<Bytes32>,
        root: Bytes32,
        snapshotHeight: Long
    ): CommitmentPathsAtRoot =
        unsupportedQuery("commitment_paths_at_root")
    public suspend fun getPrivacyScan(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 =
        unsupportedQuery("privacy_scan")
    public suspend fun getAccountInfo(address: String): CosmosAccountInfo
    public suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult

    private fun unsupportedQuery(name: String): Nothing =
        throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "Cosmos privacy query is not implemented: $name")
}

public interface CosmosHttpTransport {
    public suspend fun get(url: String, timeoutMillis: Long): String
    public suspend fun postJson(url: String, body: String, timeoutMillis: Long): String
}

public class JavaNetCosmosHttpTransport : CosmosHttpTransport {
    override suspend fun get(url: String, timeoutMillis: Long): String {
        val connection = (URL(url).openConnection() as HttpURLConnection)
        return execute(connection, timeoutMillis, configure = true)
    }

    override suspend fun postJson(url: String, body: String, timeoutMillis: Long): String {
        val connection = (URL(url).openConnection() as HttpURLConnection)
        connection.requestMethod = "POST"
        connection.connectTimeout = timeoutMillis.toInt()
        connection.readTimeout = timeoutMillis.toInt()
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json")
        OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body) }
        return execute(connection, timeoutMillis, configure = false)
    }

    private fun execute(connection: HttpURLConnection, timeoutMillis: Long, configure: Boolean): String {
        return try {
            if (configure) {
                connection.connectTimeout = timeoutMillis.toInt()
                connection.readTimeout = timeoutMillis.toInt()
                connection.setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "Cosmos request failed with HTTP $code: ${response.take(512)}"
                )
            }
            response
        } catch (e: ClairveilException) {
            throw e
        } catch (e: Exception) {
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Cosmos request failed", e)
        } finally {
            connection.disconnect()
        }
    }
}

public class HttpClairveilCosmosApi(
    private val config: ClairveilCosmosConfig,
    private val timeoutMillis: Long = 30_000,
    private val transport: CosmosHttpTransport = JavaNetCosmosHttpTransport()
) : ClairveilCosmosApi {
    private val base = config.restEndpoint.trimEnd('/')

    override suspend fun getChainReport(): CosmosChainReport {
        val tree = runCatching { parseTreeState(transport.get("$base/clairveil/privacy/v1/tree_state", timeoutMillis)) }.getOrNull()
        val audit = runCatching { transport.get("$base/clairveil/privacy/v1/audit_config", timeoutMillis) }.getOrNull()
        val disclosure = runCatching { transport.get("$base/clairveil/privacy/v1/disclosure_config", timeoutMillis) }.getOrNull()
        val circuit = runCatching { transport.get("$base/clairveil/privacy/v1/circuit_config", timeoutMillis) }.getOrNull()
        val nodeInfo = runCatching { transport.get("$base/cosmos/base/tendermint/v1beta1/node_info", timeoutMillis) }.getOrNull()
        return CosmosChainReport(
            chainId = config.chainId,
            treeState = tree,
            auditConfigJson = audit,
            disclosureConfigJson = disclosure,
            circuitConfigJson = circuit,
            nodeInfoJson = nodeInfo
        )
    }

    override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage {
        val queryParts = buildList {
            if (cursor.height > 0) add("after_height=${cursor.height}")
            if (!cursor.pageKey.isNullOrBlank()) {
                add("page=${urlEncode(cursor.pageKey)}")
            }
            cursor.limit?.takeIf { it > 0 }?.let {
                add("limit=$it")
            }
            add("event_types=deposit")
            add("event_types=shielded_transfer")
            add("event_types=withdraw")
        }
        val query = queryParts.joinToString(prefix = if (queryParts.isNotEmpty()) "?" else "", separator = "&")
        val response = transport.get("$base/clairveil/privacy/v1/events$query", timeoutMillis)
        return parseEvents(response, cursor)
    }

    override suspend fun getScanEvents(cursor: CosmosScanCursor): ScanEventsPage {
        val eventTypes = cursor.eventTypes.ifEmpty {
            listOf("deposit", "shielded_transfer", "withdraw")
        }
        val queryParts = buildList {
            if (cursor.height > 0) add("after_height=${cursor.height}")
            if (cursor.sequence > 0) add("after_sequence=${cursor.sequence}")
            cursor.limit?.takeIf { it > 0 }?.let {
                add("limit=$it")
            }
            eventTypes.forEach { eventType ->
                add("event_types=${urlEncode(eventType)}")
            }
        }
        val query = queryParts.joinToString(prefix = if (queryParts.isNotEmpty()) "?" else "", separator = "&")
        val response = transport.get("$base/clairveil/privacy/v1/scan_events$query", timeoutMillis)
        return parseScanEvents(response, cursor)
    }

    override suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo {
        val response = transport.get("$base/clairveil/privacy/v1/commitment/${commitment.toHex()}", timeoutMillis)
        return parseCommitmentInfo(response)
    }

    override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean {
        val response = transport.get("$base/clairveil/privacy/v1/nullifier/${nullifier.toHex()}", timeoutMillis)
        val json = JSONObject(response)
        return json.optBoolean("used", json.optBoolean("found", json.optBoolean("is_used", false)))
    }

    override suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> {
        val unique = nullifiers.distinct()
        if (unique.isEmpty()) return emptyList()
        return unique.chunked(NULLIFIER_BATCH_LIMIT).flatMap { chunk ->
            val body = JSONObject()
                .put("nullifiers", JSONArray(chunk.map { it.toHex() }))
                .toString()
            val response = transport.postJson("$base/clairveil/privacy/v1/nullifiers", body, timeoutMillis)
            parseNullifierStatuses(response, chunk)
        }
    }

    override suspend fun getMerklePath(commitment: Bytes32): MerklePath {
        val response = transport.get("$base/clairveil/privacy/v1/merkle_path/${commitment.toHex()}", timeoutMillis)
        val leafIndex = runCatching {
            getCommitmentInfo(commitment).leafIndex
        }.getOrNull()
        return parseMerklePath(response, leafIndex)
    }

    override suspend fun getAuditConfig(): AuditConfig {
        val response = transport.get("$base/clairveil/privacy/v1/audit_config", timeoutMillis)
        return parseAuditConfig(response)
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
        snapshotHeight: Long
    ): CommitmentPathsAtRoot {
        val body = JSONObject()
            .put("commitment_hexes", JSONArray(commitments.map { it.toHex() }))
            .put("root_hex", root.toHex())
            .put("snapshot_height", snapshotHeight)
        val response = transport.postJson(
            "$base/clairveil/privacy/v1/commitment_paths_at_root",
            body.toString(),
            timeoutMillis
        )
        return parseCommitmentPathsAtRoot(response)
    }

    override suspend fun getPrivacyScan(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 {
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
        val response = transport.postJson("$base/clairveil/privacy/v1/privacy_scan", body.toString(), timeoutMillis)
        return parsePrivacyScan(response, cursor)
    }

    override suspend fun getAccountInfo(address: String): CosmosAccountInfo {
        val preferred = runCatching {
            transport.get("$base/cosmos/auth/v1beta1/account_info/$address", timeoutMillis)
        }.getOrNull()
        val response = preferred ?: transport.get("$base/cosmos/auth/v1beta1/accounts/$address", timeoutMillis)
        return parseAccountInfo(address, response)
    }

    override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult {
        val body = JSONObject()
            .put("tx_bytes", Base64.toBase64String(txRaw))
            .put("mode", "BROADCAST_MODE_SYNC")
            .toString()
        val response = transport.postJson("$base/cosmos/tx/v1beta1/txs", body, timeoutMillis)
        val accepted = parseCosmosTxResult(response)
        if (accepted.code != 0 || accepted.height.orZero() > 0 || accepted.txHash.isBlank()) return accepted

        val deadline = System.currentTimeMillis() + timeoutMillis
        var lastError: Throwable? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                val committed =
                    transport.get(
                        "$base/cosmos/tx/v1beta1/txs/${urlEncode(accepted.txHash)}",
                        timeoutMillis = minOf(TX_CONFIRMATION_REQUEST_TIMEOUT_MILLIS, timeoutMillis)
                    ).let(::parseCosmosTxResult)
                if (committed.height.orZero() > 0 || committed.code != 0) return committed
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                lastError = error
            }
            try {
                Thread.sleep(TX_CONFIRMATION_POLL_MILLIS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Cosmos transaction confirmation was cancelled").apply {
                    initCause(interrupted)
                }
            }
        }
        throw ClairveilException(
            ClairveilErrorCode.QUERY_UNAVAILABLE,
            "Cosmos transaction confirmation timed out for ${accepted.txHash}",
            lastError
        )
    }

    private fun parseCosmosTxResult(response: String): CosmosTxResult {
        val json = JSONObject(response)
        val txResponse = json.optJSONObject("tx_response") ?: json
        return CosmosTxResult(
            txHash = txResponse.optString("txhash", txResponse.optString("tx_hash")),
            height = txResponse.optString("height", "").toLongOrNull(),
            code = txResponse.optInt("code", 0),
            rawLog = txResponse.optString("raw_log", "").takeIf { it.isNotBlank() }
        )
    }

    private fun parseTreeState(response: String): TreeState {
        val json = JSONObject(response)
        val state = json.optJSONObject("tree_state") ?: json.optJSONObject("state") ?: json
        return TreeState(
            root = parseFieldElement(state.optString("root", state.optString("root_hash"))),
            height = state.optString("height", state.optString("leaf_count", "0")).toLong(),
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

    private fun parseNullifierStatuses(response: String, requested: List<Bytes32>): List<NullifierStatus> {
        val json = JSONObject(response)
        val array = json.optJSONArray("statuses")
            ?: json.optJSONArray("nullifiers")
            ?: json.optJSONArray("items")
            ?: JSONArray()
        val byNullifier = LinkedHashMap<Bytes32, NullifierUsage>()
        val invalidNullifiers = LinkedHashSet<Bytes32>()
        fun addStatus(nullifier: Bytes32, usage: NullifierUsage) {
            if (nullifier in invalidNullifiers) return
            val previous = byNullifier[nullifier]
            if (previous != null && previous != usage) {
                byNullifier.remove(nullifier)
                invalidNullifiers += nullifier
                return
            }
            byNullifier[nullifier] = usage
        }
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
            if (item != null) {
                val nullifierHex = item.optStringAny("nullifier", "nullifier_hex", "nullifierHex")
                if (nullifierHex.isBlank()) continue
                val used = item.optStrictBooleanCompat("used", "found", "is_used", "isUsed")
                val usage = when (used) {
                    true -> NullifierUsage.SPENT
                    false -> NullifierUsage.VERIFIED_UNSPENT
                    null -> NullifierUsage.UNKNOWN
                }
                addStatus(parseFieldElement(nullifierHex), usage)
            } else {
                val nullifier = parseFieldElement(array.getString(index))
                addStatus(nullifier, NullifierUsage.SPENT)
            }
        }
        if (byNullifier.isEmpty()) {
            requested.forEach { nullifier ->
                val used = json.optStrictBooleanCompat(nullifier.toHex(), "0x${nullifier.toHex()}")
                if (used != null) {
                    addStatus(
                        nullifier,
                        if (used) NullifierUsage.SPENT else NullifierUsage.VERIFIED_UNSPENT
                    )
                }
            }
        }
        return requested.map { nullifier ->
            NullifierStatus(nullifier = nullifier, usage = byNullifier[nullifier] ?: NullifierUsage.UNKNOWN)
        }
    }

    private fun parseAuditConfig(response: String): AuditConfig {
        val json = JSONObject(response)
        val configJson = json.optJSONObject("audit_config") ?: json.optJSONObject("config") ?: json
        return AuditConfig(
            auditMasterPubKeyHex = configJson.optStringAny(
                "audit_master_pubkey",
                "audit_master_pubkey_hex",
                "auditMasterPubKey",
                "auditMasterPubKeyHex"
            ),
            auditKeyId = configJson.optStringAny("audit_key_id", "auditKeyId"),
            auditKeyEpoch = configJson.optLongCompat("audit_key_epoch", "auditKeyEpoch") ?: 0L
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
                io.clairveil.core.CircuitArtifact(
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

    private fun parseEvents(response: String, cursor: CosmosScanCursor): CosmosEventPage {
        val json = JSONObject(response)
        val array = json.optJSONArray("events")
            ?: json.optJSONArray("privacy_events")
            ?: json.optJSONArray("items")
            ?: JSONArray()
        val events = mutableListOf<NormalizedPrivacyEvent>()
        for (i in 0 until array.length()) {
            parseEvent(array.getJSONObject(i))?.let(events::add)
        }
        val pagination = json.optJSONObject("pagination")
        val nextKey = pagination?.optString("next_key", "")?.takeIf { it.isNotBlank() }
            ?: json.optString("next_key", "").takeIf { it.isNotBlank() }
            ?: if (json.optBoolean("has_more", false)) {
                val currentPage = json.optString("page", cursor.pageKey ?: "1").toLongOrNull() ?: 1L
                (currentPage + 1).toString()
            } else {
                null
            }
        return CosmosEventPage(
            events = events,
            nextCursor = nextKey?.let {
                cursor.copy(pageKey = it)
            }
        )
    }

    private fun parseScanEvents(response: String, cursor: CosmosScanCursor): ScanEventsPage {
        val json = JSONObject(response)
        val array = json.optJSONArray("events")
            ?: json.optJSONArray("scan_events")
            ?: json.optJSONArray("items")
            ?: JSONArray()
        val events = List(array.length()) { index -> parseScanEvent(array.getJSONObject(index)) }
        val nextHeight = json.optLongCompat("next_height", "nextHeight")
            ?: events.lastOrNull()?.height
            ?: cursor.height
        val nextSequence = json.optLongCompat("next_sequence", "nextSequence")
            ?: events.lastOrNull()?.sequence
            ?: cursor.sequence
        val limit = json.optLongCompat("limit")?.toInt()
            ?: cursor.limit
            ?: 0
        return ScanEventsPage(
            events = events,
            nextCursor = ScanCursor(
                chainId = config.chainId,
                heightOrBlock = nextHeight,
                sequence = nextSequence,
                limit = cursor.limit,
                eventTypes = cursor.eventTypes
            ),
            limit = limit,
            hasMore = json.optBooleanCompat("has_more", "hasMore") ?: false,
            scanFormatVersion = json.optLongCompat("scan_format_version", "scanFormatVersion")?.toInt() ?: 0,
            viewTagVersion = json.optLongCompat("view_tag_version", "viewTagVersion")?.toInt() ?: 0
        )
    }

    private fun parseScanEvent(json: JSONObject): ScanEvent {
        val outputs = json.optJSONArray("outputs") ?: JSONArray()
        val nullifiers = json.optJSONArray("nullifier_hexes")
            ?: json.optJSONArray("nullifierHexes")
            ?: json.optJSONArray("nullifiers")
        return ScanEvent(
            sequence = json.optLongCompat("sequence") ?: 0L,
            height = json.optLongCompat("height") ?: 0L,
            txHashHex = json.optStringAny("tx_hash_hex", "txHashHex", "tx_hash", "txhash"),
            eventType = json.optStringAny("event_type", "eventType", "type"),
            outputs = List(outputs.length()) { index -> parseScanOutput(outputs.getJSONObject(index)) },
            nullifiers = parseBytes32Array(nullifiers)
        )
    }

    private fun parseScanOutput(json: JSONObject): ScanOutput =
        ScanOutput(
            outputIndex = json.optLongCompat("output_index", "outputIndex")?.toInt() ?: 0,
            commitment = json.optStringAny("commitment_hex", "commitmentHex", "commitment")
                .takeIf { it.isNotBlank() }
                ?.let(::parseFieldElement),
            encryptedNoteHex = json.optStringAny("encrypted_note_hex", "encryptedNoteHex", "encrypted_note")
                .takeIf { it.isNotBlank() },
            cipherTextHex = json.optStringAny("cipher_text_hex", "cipherTextHex", "cipher_text")
                .takeIf { it.isNotBlank() },
            viewTag = json.optStringAny("view_tag_hex", "viewTagHex", "view_tag")
                .takeIf { it.isNotBlank() }
                ?.let { Hex.decode(it) },
            leafIndexFound = json.optBooleanCompat("leaf_index_found", "leafIndexFound") ?: false,
            leafIndex = json.optLongCompat("leaf_index", "leafIndex")
        )

    private fun parsePrivacyScan(response: String, cursor: PrivacyScanCursorV1): PrivacyScanPageV2 {
        val json = JSONObject(response)
        val summariesArray = json.optJSONArray("summaries") ?: JSONArray()
        val outputsArray = json.optJSONArray("outputs") ?: JSONArray()
        val nextCursorJson = json.optJSONObject("next_cursor")
            ?: json.optJSONObject("nextCursor")
            ?: throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Privacy scan response is missing next_cursor"
            )
        return PrivacyScanPageV2(
            summaries = List(summariesArray.length()) { index ->
                parsePrivacyScanSummary(summariesArray.getJSONObject(index))
            },
            outputs = List(outputsArray.length()) { index ->
                parsePrivacyScanOutput(outputsArray.getJSONObject(index))
            },
            nextCursor = parsePrivacyScanCursor(nextCursorJson, cursor),
            hasMore = json.optBooleanCompat("has_more", "hasMore") ?: false,
            outputLimit = json.optLongCompat("output_limit", "outputLimit")?.toInt() ?: 0,
            eventLimit = json.optLongCompat("event_limit", "eventLimit")?.toInt() ?: 0,
            maxEncodedBytes = json.optLongCompat("max_encoded_bytes", "maxEncodedBytes") ?: 0L,
            scannedEventCount = json.optLongCompat("scanned_event_count", "scannedEventCount")?.toInt() ?: 0,
            encodedBytes = json.optLongCompat("encoded_bytes", "encodedBytes") ?: 0L,
            scanSchemaVersion = json.optStringAny("scan_schema_version", "scanSchemaVersion")
                .ifBlank { ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION }
        ).validateAfter(cursor)
    }

    private fun parsePrivacyScanCursor(json: JSONObject, previous: PrivacyScanCursorV1): PrivacyScanCursorV1 =
        previous.copy(
            height = json.optLongCompat("height") ?: 0L,
            globalSequence = json.optLongCompat("global_sequence", "globalSequence") ?: 0L,
            outputIndex = json.optLongCompat("output_index", "outputIndex")?.toInt() ?: 0
        )

    private fun parsePrivacyScanSummary(json: JSONObject): PrivacyScanSummaryV2 =
        PrivacyScanSummaryV2(
            globalSequence = json.optLongCompat("global_sequence", "globalSequence") ?: 0L,
            height = json.optLongCompat("height") ?: 0L,
            txHash = json.optBytesAny("tx_hash", "txHash", "tx_hash_hex", "txHashHex"),
            eventType = json.optStringAny("event_type", "eventType"),
            nullifiers = parseBytes32JsonArray(
                json.optJSONArray("nullifiers")
                    ?: json.optJSONArray("nullifier_hexes")
                    ?: json.optJSONArray("nullifierHexes")
            ),
            outputCount = json.optLongCompat("output_count", "outputCount")?.toInt() ?: 0,
            circuitSetId = json.optStringAny("circuit_set_id", "circuitSetId"),
            payloadVersion = json.optStringAny("payload_version", "payloadVersion"),
            scanSchemaVersion = json.optStringAny("scan_schema_version", "scanSchemaVersion")
                .ifBlank { ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION },
            auditKeyId = json.optStringAny("audit_key_id", "auditKeyId"),
            auditKeyEpoch = json.optLongCompat("audit_key_epoch", "auditKeyEpoch") ?: 0L,
            auditTargetPubKey = json.optBytesAny("audit_target_pubkey", "auditTargetPubkey", "audit_target_pubkey_hex"),
            effectId = json.optBytesAny("effect_id", "effectId", "effect_id_hex")
        )

    private fun parsePrivacyScanOutput(json: JSONObject): PrivacyScanOutputV2 =
        PrivacyScanOutputV2(
            globalSequence = json.optLongCompat("global_sequence", "globalSequence") ?: 0L,
            height = json.optLongCompat("height") ?: 0L,
            outputIndex = json.optLongCompat("output_index", "outputIndex")?.toInt() ?: 0,
            effectId = json.optBytesAny("effect_id", "effectId", "effect_id_hex"),
            commitment = json.optBytes32Any("commitment", "commitment_hex", "commitmentHex")
                .takeIf { it.isNotEmpty() }
                ?.let { Bytes32.from(it) },
            ciphertext = json.optBytesAny("ciphertext", "cipher_text", "cipherText", "cipher_text_hex", "cipherTextHex"),
            encryptedNote = json.optBytesAny("encrypted_note", "encryptedNote", "encrypted_note_hex", "encryptedNoteHex"),
            viewTag = json.optBytesAny("view_tag", "viewTag", "view_tag_hex", "viewTagHex"),
            leafIndex = json.optLongCompat("leaf_index", "leafIndex"),
            leafIndexFound = json.optBooleanCompat("leaf_index_found", "leafIndexFound") ?: false,
            userPrivacyPolicy = json.optLongCompat("user_privacy_policy", "userPrivacyPolicy")?.toInt() ?: 0,
            userDisclosureMode = json.optStringAny("user_disclosure_mode", "userDisclosureMode"),
            userDisclosureDigest = json.optBytesAny(
                "user_disclosure_digest",
                "userDisclosureDigest",
                "user_disclosure_digest_hex"
            ),
            userDisclosureTargetPubKey = json.optBytesAny(
                "user_disclosure_target_pubkey",
                "userDisclosureTargetPubkey",
                "user_disclosure_target_pubkey_hex"
            ),
            userDisclosurePayload = json.optBytesAny("user_disclosure_payload", "userDisclosurePayload"),
            fullDisclosureDigest = json.optBytesAny(
                "full_disclosure_digest",
                "fullDisclosureDigest",
                "full_disclosure_digest_hex"
            ),
            auditDisclosurePayload = json.optBytesAny("audit_disclosure_payload", "auditDisclosurePayload"),
            selfViewDisclosurePayload = json.optBytesAny("self_view_disclosure_payload", "selfViewDisclosurePayload"),
            circuitSetId = json.optStringAny("circuit_set_id", "circuitSetId"),
            payloadVersion = json.optStringAny("payload_version", "payloadVersion"),
            scanSchemaVersion = json.optStringAny("scan_schema_version", "scanSchemaVersion")
                .ifBlank { ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION },
            auditKeyId = json.optStringAny("audit_key_id", "auditKeyId"),
            auditKeyEpoch = json.optLongCompat("audit_key_epoch", "auditKeyEpoch") ?: 0L,
            auditTargetPubKey = json.optBytesAny("audit_target_pubkey", "auditTargetPubkey", "audit_target_pubkey_hex"),
            txHash = json.optBytesAny("tx_hash", "txHash", "tx_hash_hex", "txHashHex"),
            eventType = json.optStringAny("event_type", "eventType")
        )

    private fun parseEvent(json: JSONObject): NormalizedPrivacyEvent? {
        val attributes = json.attributesMap()
        val type = json.optString("type", json.optString("event_type")).lowercase()
        val height = json.optString("height", json.optString("block_height", "0")).toLongOrNull() ?: 0L
        val txHash = json.optString("tx_hash", json.optString("txhash", json.optString("tx_hash_hex", "")))
        return when (type) {
            "deposit", "msg_deposit" -> {
                val encryptedHex = json.optString("encrypted_note").ifBlank { attributes["encrypted_note"].orEmpty() }
                val commitmentHex = json.optString("commitment", json.optString("note_commitment"))
                    .ifBlank { attributes["commitment"].orEmpty() }
                if (encryptedHex.isBlank() || commitmentHex.isBlank()) return null
                val encrypted = parseEncryptedNoteOrNull(encryptedHex) ?: return null
                val commitment = parseFieldElement(commitmentHex)
                NormalizedPrivacyEvent.Deposit(height, txHash, commitment, encrypted)
            }
            "shielded_transfer", "transfer", "msg_transfer", "batch_transfer", "msg_batch_transfer" -> {
                val encryptedNotes = listOfNotNull(
                    json.optString("cipher_text_1").ifBlank { attributes["cipher_text_1"].orEmpty() }.takeIf { it.isNotBlank() },
                    json.optString("cipher_text_2").ifBlank { attributes["cipher_text_2"].orEmpty() }.takeIf { it.isNotBlank() },
                    json.optString("encrypted_note_1").ifBlank { attributes["encrypted_note_1"].orEmpty() }.takeIf { it.isNotBlank() },
                    json.optString("encrypted_note_2").ifBlank { attributes["encrypted_note_2"].orEmpty() }.takeIf { it.isNotBlank() }
                ).mapNotNull(::parseTransferEncryptedNoteOrNull)
                val commitments = parseBytes32Array(json.optJSONArray("commitments") ?: json.optJSONArray("new_commitments"))
                    .ifEmpty {
                        listOfNotNull(
                            attributes["commitment_1"]?.takeIf { it.isNotBlank() },
                            attributes["commitment_2"]?.takeIf { it.isNotBlank() }
                        ).map(::parseFieldElement)
                    }
                val nullifiers = parseBytes32Array(json.optJSONArray("nullifiers"))
                    .ifEmpty {
                        listOfNotNull(
                            attributes["nullifier_1"]?.takeIf { it.isNotBlank() },
                            attributes["nullifier_2"]?.takeIf { it.isNotBlank() },
                            attributes["nullifier"]?.takeIf { it.isNotBlank() }
                        ).map(::parseFieldElement)
                    }
                NormalizedPrivacyEvent.ShieldedTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitments = commitments,
                    encryptedNotes = encryptedNotes,
                    nullifiers = nullifiers,
                    userPrivacyPolicy = parseUserPrivacyPolicy(attributes["user_privacy_policy"]),
                    userDisclosureMode = parseUserDisclosureMode(attributes["user_disclosure_mode"]),
                    preparedUserDisclosure = parsePreparedDisclosure(
                        digestHex = attributes["user_disclosure_digest"],
                        targetPubKeyHex = attributes["user_disclosure_target_pubkey"],
                        payloadHex = attributes["user_disclosure_payload"]
                    ),
                    preparedAuditDisclosure = parsePreparedDisclosure(
                        digestHex = attributes["audit_disclosure_digest"],
                        targetPubKeyHex = attributes["audit_disclosure_target_pubkey"],
                        payloadHex = attributes["audit_disclosure_payload"]
                    ),
                    preparedSelfViewDisclosure = parsePreparedDisclosure(
                        digestHex = attributes["self_view_disclosure_digest"],
                        targetPubKeyHex = null,
                        payloadHex = attributes["self_view_disclosure_payload"]
                    )
                )
            }
            "withdraw", "msg_withdraw" -> {
                val nullifier = json.optString("nullifier")
                    .ifBlank { json.optString("nullifier_hex") }
                    .ifBlank { attributes["nullifier"].orEmpty() }
                    .ifBlank { attributes["nullifier_hex"].orEmpty() }
                    .takeIf { it.isNotBlank() }
                    ?.let { runCatching { parseFieldElement(it) }.getOrNull() }
                    ?: return null
                NormalizedPrivacyEvent.ShieldedTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitments = emptyList(),
                    encryptedNotes = emptyList(),
                    nullifiers = listOf(nullifier)
                )
            }
            else -> null
        }
    }

    private fun JSONObject.attributesMap(): Map<String, String> {
        val array = optJSONArray("attributes") ?: return emptyMap()
        return buildMap {
            for (index in 0 until array.length()) {
                val attribute = array.optJSONObject(index) ?: continue
                val key = attribute.optString("key").takeIf { it.isNotBlank() } ?: continue
                val value = attribute.optString("value")
                put(key, value)
            }
        }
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

    private fun parseAccountInfo(address: String, response: String): CosmosAccountInfo {
        val json = JSONObject(response)
        val account = json.optJSONObject("info")
            ?: json.optJSONObject("account")
            ?: json.optJSONObject("base_account")
            ?: json
        return CosmosAccountInfo(
            address = address,
            accountNumber = account.optString("account_number", "0").parseUnsignedLongOrZero(),
            sequence = account.optString("sequence", "0").parseUnsignedLongOrZero(),
            publicKeyTypeUrl = account.optJSONObject("pub_key")?.optString("@type"),
            publicKeyBytes = account.optJSONObject("pub_key")
                ?.optString("key", "")
                ?.takeIf { it.isNotBlank() }
                ?.let { Base64.decode(it) }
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

    private fun parseEncryptedNoteOrNull(value: String): EncryptedNote? =
        runCatching { EncryptedNote.fromBytes(Hex.decode(value)) }.getOrNull()

    private fun parseTransferEncryptedNoteOrNull(value: String): EncryptedNote? =
        runCatching { EncryptedNote.fromEciesBytes(Hex.decode(value)) }.getOrNull()

    private fun parsePreparedDisclosure(
        digestHex: String?,
        targetPubKeyHex: String?,
        payloadHex: String?
    ): PreparedDisclosure {
        val digest = digestHex?.takeIf { it.isNotBlank() }?.let(::parseFieldElement)
        val targetPubKey = targetPubKeyHex?.takeIf { it.isNotBlank() }?.let(Hex::decode) ?: ByteArray(0)
        val payload = payloadHex?.takeIf { it.isNotBlank() }?.let(Hex::decode) ?: ByteArray(0)
        return PreparedDisclosure(
            digest = digest,
            targetPubKey = targetPubKey,
            payload = payload
        )
    }

    private fun parseUserPrivacyPolicy(value: String?): Int {
        val normalized = value?.trim().orEmpty()
        if (normalized.isEmpty()) return 0
        return normalized.toIntOrNull() ?: when (normalized.lowercase()) {
            "all-private" -> 0
            "amount" -> 1
            "to" -> 2
            "amount-to" -> 3
            "from" -> 4
            "amount-from" -> 5
            "from-to" -> 6
            "amount-from-to" -> 7
            else -> 0
        }
    }

    private fun parseUserDisclosureMode(value: String?): Int {
        val normalized = value?.trim().orEmpty()
        if (normalized.isEmpty()) return UserDisclosureMode.NONE.wireValue
        return normalized.toIntOrNull() ?: when (normalized.uppercase()) {
            "USER_DISCLOSURE_MODE_NONE", "NONE" -> UserDisclosureMode.NONE.wireValue
            "USER_DISCLOSURE_MODE_PUBLIC", "PUBLIC" -> UserDisclosureMode.PUBLIC.wireValue
            "USER_DISCLOSURE_MODE_RECIPIENT_ENCRYPTED", "RECIPIENT_ENCRYPTED", "RECIPIENT-ENCRYPTED" ->
                UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue
            else -> UserDisclosureMode.NONE.wireValue
        }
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

    private fun String.parseUnsignedLongOrZero(): Long =
        takeIf { it.isNotBlank() }?.let(java.lang.Long::parseUnsignedLong) ?: 0L

    private companion object {
        const val NULLIFIER_BATCH_LIMIT = 1_000
        const val TX_CONFIRMATION_POLL_MILLIS = 500L
        const val TX_CONFIRMATION_REQUEST_TIMEOUT_MILLIS = 5_000L
    }
}

internal fun CosmosEventPage.toScanPage(chainId: String): ScanPage {
    val next = nextCursor?.let {
        ScanCursor(
            chainId = chainId,
            heightOrBlock = it.height,
            pageToken = it.pageKey,
            limit = it.limit,
            sequence = it.sequence,
            eventTypes = it.eventTypes
        )
    }
    return ScanPage(events = events, nextCursor = next, hasMore = next != null)
}

internal fun ScanEventsPage.toScanPage(): ScanPage =
    ScanPage(
        events = events.mapNotNull { it.toNormalizedPrivacyEvent() },
        nextCursor = nextCursor,
        hasMore = hasMore
    )

internal fun ScanCursor.toCosmosScanCursor(): CosmosScanCursor =
    CosmosScanCursor(
        height = heightOrBlock,
        pageKey = pageToken,
        limit = limit,
        sequence = sequence,
        eventTypes = eventTypes
    )

internal fun Throwable.shouldFallbackFromScanEvents(): Boolean {
    if (this !is ClairveilException) return false
    if (code == ClairveilErrorCode.UNSUPPORTED_OPERATION || code == ClairveilErrorCode.QUERY_UNAVAILABLE) {
        return true
    }
    if (code != ClairveilErrorCode.NETWORK_ERROR) return false
    val text = message.orEmpty().lowercase()
    return "http 404" in text ||
        "http 405" in text ||
        "http 501" in text ||
        "not found" in text ||
        "method not allowed" in text
}

internal fun Throwable.shouldFallbackFromPrivacyScan(): Boolean {
    if (this !is ClairveilException) return false
    if (code == ClairveilErrorCode.UNSUPPORTED_OPERATION || code == ClairveilErrorCode.QUERY_UNAVAILABLE) {
        return true
    }
    if (code != ClairveilErrorCode.NETWORK_ERROR) return false
    val text = message.orEmpty().lowercase()
    return "http 404" in text ||
        "http 405" in text ||
        "http 501" in text ||
        "not found" in text ||
        "method not allowed" in text
}

private fun ScanEvent.toNormalizedPrivacyEvent(): NormalizedPrivacyEvent? {
    val sortedOutputs = outputs.sortedBy { it.outputIndex }
    return when (eventType.lowercase()) {
        "deposit", "msg_deposit" -> {
            val output = sortedOutputs.firstOrNull() ?: return null
            val commitment = output.commitment ?: return null
            val encrypted = output.encryptedNoteHex
                ?.let { runCatching { EncryptedNote.fromBytes(Hex.decode(it)) }.getOrNull() }
                ?: return null
            NormalizedPrivacyEvent.Deposit(
                heightOrBlock = height,
                txHash = txHashHex,
                commitment = commitment,
                encryptedNote = encrypted
            )
        }
        "shielded_transfer", "transfer", "msg_transfer" -> {
            val commitments = sortedOutputs.mapNotNull { it.commitment }
            val encryptedNotes = sortedOutputs.mapNotNull { output ->
                val cipherText = output.cipherTextHex ?: output.encryptedNoteHex
                cipherText?.let { runCatching { EncryptedNote.fromEciesBytes(Hex.decode(it)) }.getOrNull() }
            }
            NormalizedPrivacyEvent.ShieldedTransfer(
                heightOrBlock = height,
                txHash = txHashHex,
                commitments = commitments,
                encryptedNotes = encryptedNotes,
                nullifiers = nullifiers
            )
        }
        "withdraw", "msg_withdraw" ->
            NormalizedPrivacyEvent.ShieldedTransfer(
                heightOrBlock = height,
                txHash = txHashHex,
                commitments = emptyList(),
                encryptedNotes = emptyList(),
                nullifiers = nullifiers
            )
        else -> null
    }
}

private fun Long?.orZero(): Long = this ?: 0L
