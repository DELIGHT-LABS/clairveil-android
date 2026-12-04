package io.clairveil.cosmos.query

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.cosmos.account.CosmosAccountInfo
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.transaction.CosmosTxResult
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.rest.HttpClairveilPrivacyApi
import io.clairveil.query.rest.JavaNetPrivacyHttpTransport
import io.clairveil.query.rest.PrivacyHttpException
import io.clairveil.query.rest.PrivacyHttpTransport
import io.clairveil.query.rest.PrivacyRestConfig
import io.clairveil.query.runtime.PinnedRuntimeQueries
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

public class HttpClairveilCosmosApi private constructor(
    config: ClairveilCosmosConfig,
    private val timeoutMillis: Long,
    private val transport: PrivacyHttpTransport,
    queries: HttpClairveilPrivacyApi
) : ClairveilCosmosApi, ClairveilPrivacyReadApi by queries, PinnedRuntimeQueries by queries {
    public constructor(config: ClairveilCosmosConfig, timeoutMillis: Long = 30_000, transport: PrivacyHttpTransport = JavaNetPrivacyHttpTransport()) :
        this(config, timeoutMillis, transport, HttpClairveilPrivacyApi(PrivacyRestConfig(config.restEndpoint, config.chainId), timeoutMillis, transport))

    private val base = config.restEndpoint.trimEnd('/')

    override suspend fun getAccountInfo(address: String): CosmosAccountInfo {
        val response = try {
            transport.get("$base/cosmos/auth/v1beta1/account_info/$address", timeoutMillis)
        } catch (error: PrivacyHttpException) {
            if (error.status != 404 && error.status != 501) throw error
            transport.get("$base/cosmos/auth/v1beta1/accounts/$address", timeoutMillis)
        }
        return parseAccountInfo(address, response)
    }

    override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = broadcastTx(txRaw) {}

    override suspend fun getCommittedTx(txHash: String): CosmosTxResult = receipt(txHash, timeoutMillis)

    private suspend fun receipt(txHash: String, timeout: Long): CosmosTxResult {
        require(TX_HASH.matches(txHash)) { "Invalid Cosmos transaction hash" }
        val result = parseCosmosTxResult(transport.get("$base/cosmos/tx/v1beta1/txs/${urlEncode(txHash)}", timeout))
        require(txHash.equals(result.txHash, ignoreCase = true) && result.height.orZero() > 0) { "Invalid committed Cosmos receipt" }
        return result
    }

    override suspend fun broadcastTx(txRaw: ByteArray, onAccepted: suspend (String) -> Unit): CosmosTxResult {
        val body = JSONObject()
            .put("tx_bytes", Base64.toBase64String(txRaw))
            .put("mode", "BROADCAST_MODE_SYNC")
            .toString()
        val response = transport.postJson("$base/cosmos/tx/v1beta1/txs", body, timeoutMillis)
        val accepted = parseCosmosTxResult(response)
        if (accepted.code != 0) return accepted
        require(accepted.txHash.isNotBlank()) { "Missing Cosmos broadcast hash" }
        onAccepted(accepted.txHash)
        if (accepted.height.orZero() > 0) return accepted

        val start = System.nanoTime()
        fun remaining() = timeoutMillis - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        while (remaining() > 0) {
            currentCoroutineContext().ensureActive()
            try {
                return receipt(accepted.txHash, remaining().coerceIn(1, TX_CONFIRMATION_REQUEST_TIMEOUT_MILLIS))
            } catch (error: PrivacyHttpException) {
                if (error.status != 404) throw error
            }
            delay(minOf(TX_CONFIRMATION_POLL_MILLIS, remaining()))
        }
        throw ClairveilException(
            ClairveilErrorCode.QUERY_UNAVAILABLE,
            "Cosmos transaction confirmation timed out for ${accepted.txHash}"
        )
    }

    private fun parseCosmosTxResult(response: String): CosmosTxResult {
        val json = JSONObject(response)
        val txResponse = json.getJSONObject("tx_response")
        return CosmosTxResult(
            txHash = (txResponse.get("txhash") as String).also { require(TX_HASH.matches(it)) { "Invalid Cosmos transaction hash" } },
            height = txResponse.uint("height"),
            code = txResponse.uint("code").also { require(it <= Int.MAX_VALUE) }.toInt(),
            rawLog = txResponse.optString("raw_log", "").takeIf { it.isNotBlank() }
        )
    }

    private fun parseAccountInfo(address: String, response: String): CosmosAccountInfo {
        val json = JSONObject(response)
        val wrapper = json.optJSONObject("info")
            ?: json.optJSONObject("account")
            ?: json.optJSONObject("base_account")
            ?: error("Missing Cosmos account")
        val account = wrapper.optJSONObject("base_account") ?: wrapper.optJSONObject("base_vesting_account")?.getJSONObject("base_account") ?: wrapper
        require(account.get("address") == address) { "Cosmos account query returned a different address" }
        return CosmosAccountInfo(
            address = address,
            accountNumber = account.uint("account_number"),
            sequence = account.uint("sequence"),
            publicKeyTypeUrl = account.optJSONObject("pub_key")?.optString("@type"),
            publicKeyBytes = account.optJSONObject("pub_key")
                ?.optString("key", "")
                ?.takeIf { it.isNotBlank() }
                ?.let { Base64.decode(it) }
        )
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun JSONObject.uint(field: String): Long {
        val raw = get(field)
        require((raw is Number || raw is String) && UINT.matches(raw.toString())) { "Invalid Cosmos $field" }
        return raw.toString().toLong()
    }

    private companion object {
        val TX_HASH = Regex("[0-9a-fA-F]{64}")
        val UINT = Regex("0|[1-9][0-9]*")
        const val TX_CONFIRMATION_POLL_MILLIS = 500L
        const val TX_CONFIRMATION_REQUEST_TIMEOUT_MILLIS = 5_000L
    }
}
