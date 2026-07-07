package io.clairveil.cosmos

import android.util.Base64
import io.clairveil.core.AuditConfig
import io.clairveil.core.Bytes32
import io.clairveil.core.CircuitConfig
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.CommitmentInfo
import io.clairveil.core.DisclosureConfig
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.NullifierStatus
import io.clairveil.core.ReserveState
import io.clairveil.core.ScanCursor
import io.clairveil.core.ScanEventsPage
import io.clairveil.core.ScanPage
import io.clairveil.core.TreeState
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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

    override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean {
        val response = transport.get("$base/clairveil/privacy/v1/nullifier/${nullifier.toHex()}", timeoutMillis)
        val json = JSONObject(response)
        return json.optBoolean("used", json.optBoolean("found", json.optBoolean("is_used", false)))
    }

    override suspend fun getMerklePath(commitment: Bytes32): MerklePath {
        val response = transport.get("$base/clairveil/privacy/v1/merkle_path/${commitment.toHex()}", timeoutMillis)
        val leafIndex = runCatching {
            val info = transport.get("$base/clairveil/privacy/v1/commitment/${commitment.toHex()}", timeoutMillis)
            JSONObject(info).optString("leaf_index", "").toLongOrNull()
        }.getOrNull()
        return parseMerklePath(response, leafIndex)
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
            .put("tx_bytes", Base64.encodeToString(txRaw, Base64.NO_WRAP))
            .put("mode", "BROADCAST_MODE_SYNC")
            .toString()
        val response = transport.postJson("$base/cosmos/tx/v1beta1/txs", body, timeoutMillis)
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
            nextCursor = nextKey?.let { CosmosScanCursor(height = cursor.height, pageKey = it, limit = cursor.limit) }
        )
    }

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
            "shielded_transfer", "transfer", "msg_transfer" -> {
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
                    nullifiers = nullifiers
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
                ?.let { Base64.decode(it, Base64.NO_WRAP) }
        )
    }

    private fun parseBytes32Array(array: JSONArray?): List<Bytes32> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> parseFieldElement(array.getString(index)) }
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

    private fun parseEncryptedNoteOrNull(value: String): EncryptedNote? =
        runCatching { EncryptedNote.fromBytes(Hex.decode(value)) }.getOrNull()

    private fun parseTransferEncryptedNoteOrNull(value: String): EncryptedNote? =
        runCatching { EncryptedNote.fromEciesBytes(Hex.decode(value)) }.getOrNull()

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun String.parseUnsignedLongOrZero(): Long =
        takeIf { it.isNotBlank() }?.let(java.lang.Long::parseUnsignedLong) ?: 0L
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
    return ScanPage(events = events, nextCursor = next)
}

private fun Long?.orZero(): Long = this ?: 0L
