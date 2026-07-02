package io.clairveil.evm

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.Hex
import io.clairveil.core.TxResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL

public class JavaNetEvmRpcClient(
    rpcUrl: String,
    private val timeoutMillis: Int = 30_000,
    private val receiptPolls: Int = 20,
    private val receiptPollDelayMillis: Long = 1_500L,
    private val failureResolver: EvmTransactionFailureResolver = NoOpEvmTransactionFailureResolver
) : EvmRpcClient {
    private val endpoint = rpcUrl.trimEnd('/')

    override suspend fun call(to: String, data: ByteArray, blockTag: String): ByteArray {
        val result = resultString(
            method = "eth_call",
            params = JSONArray()
                .put(
                    JSONObject()
                        .put("to", to)
                        .put("data", "0x${Hex.encode(data)}")
                )
                .put(blockTag)
        )
        return Hex.decode(result)
    }

    override suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult {
        val response = request("eth_sendRawTransaction", JSONArray().put("0x${Hex.encode(rawTransaction)}"))
        val txHash = response.optString("result")
        val receipt = waitForReceipt(txHash)
        if (receipt != null && receipt.optString("status").equals("0x0", ignoreCase = true)) {
            val reason = resolvedFailureReason(txHash, receipt) ?: revertReason(txHash, receipt)
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "EVM transaction reverted: $txHash${reason?.let { ": $it" }.orEmpty()}"
            )
        }
        return TxResult(
            txHash = txHash,
            heightOrBlock = receipt?.optString("blockNumber")?.hexToLongOrNull(),
            rawResponse = receipt?.toString() ?: response.toString()
        )
    }

    override suspend fun getBlockNumber(): Long =
        resultString("eth_blockNumber", JSONArray()).hexToBigInteger().toLong()

    override suspend fun getBalanceWei(address: String, blockTag: String): BigInteger =
        resultString("eth_getBalance", JSONArray().put(address).put(blockTag)).hexToBigInteger()

    override suspend fun getLogs(request: EvmLogRequest): List<EvmLogEntry> {
        val filter = JSONObject()
            .put("fromBlock", request.fromBlock.toQuantityHex())
            .put("toBlock", request.toBlock?.toQuantityHex() ?: "latest")
            .put("address", request.address)
        if (request.topics.isNotEmpty()) {
            filter.put(
                "topics",
                JSONArray().apply {
                    request.topics.forEach { topic ->
                        put(topic?.let { "0x${Hex.encode(it)}" } ?: JSONObject.NULL)
                    }
                }
            )
        }
        val logs = request("eth_getLogs", JSONArray().put(filter)).optJSONArray("result") ?: JSONArray()
        return (0 until logs.length()).map { index -> logs.getJSONObject(index).toEvmLogEntry() }
    }

    override suspend fun getTransactionInput(txHash: String): ByteArray? {
        val tx = request("eth_getTransactionByHash", JSONArray().put(txHash)).optJSONObject("result") ?: return null
        val input = tx.optString("input").ifBlank { tx.optString("data") }
        return input.takeIf { it.isNotBlank() && it != "0x" }?.let(Hex::decode)
    }

    private fun resultString(method: String, params: JSONArray): String =
        request(method, params).optString("result").ifBlank {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "EVM RPC $method returned an empty result")
        }

    private fun request(method: String, params: JSONArray): JSONObject {
        return requestInternal(method, params, allowRpcError = false)
    }

    private fun requestAllowingRpcError(method: String, params: JSONArray): JSONObject {
        return requestInternal(method, params, allowRpcError = true)
    }

    private fun requestInternal(
        method: String,
        params: JSONArray,
        allowRpcError: Boolean
    ): JSONObject {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", method)
            .put("params", params)
            .toString()
        val connection = (URL(endpoint).openConnection() as HttpURLConnection)
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json")
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (code !in 200..299) {
                throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "EVM RPC HTTP $code: ${text.take(240)}")
            }
            val json = JSONObject(text)
            json.optJSONObject("error")?.let { error ->
                if (allowRpcError) return json
                throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "EVM RPC ${error.optInt("code")}: ${error.optString("message")}"
                )
            }
            json
        } catch (error: ClairveilException) {
            throw error
        } catch (error: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "EVM RPC $method failed: ${error.message ?: error::class.java.simpleName}",
                error
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun revertReason(txHash: String, receipt: JSONObject): String? {
        val tx = runCatching {
            request("eth_getTransactionByHash", JSONArray().put(txHash)).optJSONObject("result")
        }.getOrNull() ?: return null
        val to = tx.optString("to").takeIf { it.isNotBlank() } ?: return null
        val data = tx.optString("input").ifBlank { tx.optString("data") }.takeIf { it.isNotBlank() } ?: return null
        val call = JSONObject()
            .put("to", to)
            .put("data", data)
        tx.optString("from").takeIf { it.isNotBlank() }?.let { call.put("from", it) }
        tx.optString("value").takeIf { it.isNotBlank() }?.let { call.put("value", it) }
        tx.optString("gas").takeIf { it.isNotBlank() }?.let { call.put("gas", it) }
        tx.optString("gasPrice").takeIf { it.isNotBlank() }?.let { call.put("gasPrice", it) }

        val blockTag = receipt.optString("blockNumber").ifBlank { "latest" }
        val response = runCatching {
            requestAllowingRpcError("eth_call", JSONArray().put(call).put(blockTag))
        }.getOrNull() ?: return null
        val error = response.optJSONObject("error")
        if (error != null) {
            val data = error.optString("data")
            return decodeStandardRevert(data)
                ?: data.takeIf { it.isInformativeRevertData() }
                ?: error.optString("message").takeIf { it.isNotBlank() }
        }
        return decodeStandardRevert(response.optString("result"))
    }

    private fun resolvedFailureReason(txHash: String, receipt: JSONObject): String? =
        runCatching { failureResolver.resolve(txHash, receipt.toString()) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    private fun decodeStandardRevert(hex: String): String? {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        if (clean.isBlank()) return null
        val bytes = runCatching { Hex.decode(clean) }.getOrNull() ?: return null
        if (bytes.size < 68 || Hex.encode(bytes.copyOfRange(0, 4)) != "08c379a0") {
            return null
        }
        val length = BigInteger(1, bytes.copyOfRange(36, 68)).toInt()
        val start = 68
        val end = start + length
        if (length < 0 || end > bytes.size) return null
        return bytes.copyOfRange(start, end).toString(Charsets.UTF_8)
    }

    private fun String.isInformativeRevertData(): Boolean {
        val clean = trim().removePrefix("0x").removePrefix("0X")
        return clean.isNotBlank() && clean != "0" && clean.any { it != '0' }
    }

    private fun waitForReceipt(txHash: String): JSONObject? {
        if (txHash.isBlank()) return null
        repeat(receiptPolls) {
            val receipt = request("eth_getTransactionReceipt", JSONArray().put(txHash)).optJSONObject("result")
            if (receipt != null) return receipt
            Thread.sleep(receiptPollDelayMillis)
        }
        return null
    }

    private fun JSONObject.toEvmLogEntry(): EvmLogEntry =
        EvmLogEntry(
            address = optString("address").takeIf { it.isNotBlank() },
            topics = optJSONArray("topics")?.let { array ->
                (0 until array.length()).map { index -> Hex.decode(array.getString(index)) }
            }.orEmpty(),
            data = Hex.decode(optString("data").ifBlank { "0x" }),
            blockNumber = optString("blockNumber").hexToLongOrNull(),
            transactionHash = optString("transactionHash").takeIf { it.isNotBlank() },
            logIndex = optString("logIndex").hexToLongOrNull()
        )

    private fun Long.toQuantityHex(): String = "0x${toString(16)}"

    private fun String.hexToLongOrNull(): Long? =
        takeIf { it.isNotBlank() }?.let { runCatching { it.hexToBigInteger().toLong() }.getOrNull() }

    private fun String.hexToBigInteger(): BigInteger {
        val clean = trim().removePrefix("0x").removePrefix("0X").ifBlank { "0" }
        return BigInteger(clean, 16)
    }
}
