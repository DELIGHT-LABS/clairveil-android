package io.clairveil.evm.rpc

import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.transaction.TxResult
import io.clairveil.evm.event.EvmLogEntry
import io.clairveil.evm.transaction.EvmTransactionFailureResolver
import io.clairveil.evm.transaction.NoOpEvmTransactionFailureResolver
import io.clairveil.query.rest.JavaNetPrivacyHttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

public class JavaNetEvmRpcClient(
    rpcUrl: String,
    private val timeoutMillis: Int = 30_000,
    private val receiptPolls: Int = 20,
    private val receiptPollDelayMillis: Long = 1_500L,
    private val failureResolver: EvmTransactionFailureResolver = NoOpEvmTransactionFailureResolver
) : EvmRpcClient {
    private val endpoint = rpcUrl.trimEnd('/')
    private val transport = JavaNetPrivacyHttpTransport()
    init { require(timeoutMillis > 0 && receiptPolls >= 0 && receiptPollDelayMillis >= 0) }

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

    override suspend fun simulate(from: String, call: EvmCall): ByteArray = simulateAt(from, call, "latest")

    /** Sender-aware eth_call against a specific block, e.g. the parent of a recorded transaction. */
    public suspend fun simulateAt(from: String, call: EvmCall, blockTag: String): ByteArray {
        return Hex.decode(resultString("eth_call", JSONArray().put(transactionArgs(from, call)).put(blockTag)))
    }

    private fun transactionArgs(from: String, call: EvmCall): JSONObject {
        val value = call.valueWei.toBigInteger()
        require(value.signum() >= 0)
        val tx = JSONObject().put("from", from).put("to", call.to).put("data", "0x" + Hex.encode(call.data))
            .put("value", "0x" + value.toString(16))
        call.gasLimit?.let { tx.put("gas", it.toQuantityHex()) }
        return tx
    }

    public suspend fun pendingNonce(address: String): BigInteger =
        resultString("eth_getTransactionCount", JSONArray().put(address).put("pending")).hexToBigInteger()

    public suspend fun gasPrice(): BigInteger = resultString("eth_gasPrice", JSONArray()).hexToBigInteger()

    public suspend fun estimateGas(from: String, call: EvmCall): BigInteger =
        resultString("eth_estimateGas", JSONArray().put(transactionArgs(from, call))).hexToBigInteger()

    public suspend fun minedReceipt(txHash: String): JSONObject? {
        require(TX_HASH.matches(txHash))
        val response = request("eth_getTransactionReceipt", JSONArray().put(txHash))
        require(response.has("result")) { "Missing EVM receipt result" }
        if (response.isNull("result")) return null
        return response.getJSONObject("result").also {
            require(it.getString("transactionHash").equals(txHash, true) && it.getString("status") in setOf("0x0", "0x1"))
        }
    }

    override suspend fun getChainId(): Long = resultString("eth_chainId", JSONArray()).hexToBigInteger().also {
        require(it.signum() > 0 && it.bitLength() <= 63) { "Unsupported EVM chain ID" }
    }.toLong()

    override suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult = sendRawTransaction(rawTransaction) {}

    override suspend fun sendRawTransaction(rawTransaction: ByteArray, onAccepted: suspend (String) -> Unit): TxResult {
        val response = request("eth_sendRawTransaction", JSONArray().put("0x${Hex.encode(rawTransaction)}"))
        val txHash = response.get("result") as? String
        require(txHash != null && TX_HASH.matches(txHash)) { "Invalid EVM broadcast hash" }
        onAccepted(txHash)
        val receipt = waitForReceipt(txHash)
        if (receipt == null && receiptPolls > 0) throw ClairveilException(ClairveilErrorCode.QUERY_UNAVAILABLE, "Receipt pending for accepted EVM transaction $txHash")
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
        resultString("eth_blockNumber", JSONArray()).quantityLong()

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
        val logs = request("eth_getLogs", JSONArray().put(filter)).getJSONArray("result")
        return (0 until logs.length()).map { index -> logs.getJSONObject(index).toEvmLogEntry() }
    }

    override suspend fun getTransactionInput(txHash: String): ByteArray? {
        require(TX_HASH.matches(txHash)) { "Invalid EVM transaction hash" }
        val response = request("eth_getTransactionByHash", JSONArray().put(txHash))
        if (response.isNull("result")) return null
        val tx = response.getJSONObject("result")
        require(tx.getString("hash").equals(txHash, true)) { "Unexpected EVM transaction identity" }
        val input = tx.optString("input").ifBlank { tx.optString("data") }
        return input.takeIf { it.isNotBlank() && it != "0x" }?.let(Hex::decode)
    }

    private suspend fun resultString(method: String, params: JSONArray): String =
        (request(method, params).opt("result") as? String)?.takeIf { it.isNotBlank() }
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid EVM RPC $method result")

    private suspend fun request(method: String, params: JSONArray): JSONObject {
        return requestInternal(method, params, allowRpcError = false)
    }

    private suspend fun requestAllowingRpcError(method: String, params: JSONArray): JSONObject {
        return requestInternal(method, params, allowRpcError = true)
    }

    private suspend fun requestInternal(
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
        val json = JSONObject(transport.postJson(endpoint, body, timeoutMillis.toLong()))
        require(json.opt("jsonrpc") == "2.0" && json.opt("id") == 1 && json.has("result") != json.has("error")) { "Invalid JSON-RPC response" }
        if (json.has("error")) {
            val error = json.getJSONObject("error")
            if (!allowRpcError) throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "EVM RPC ${error.getInt("code")}: ${error.getString("message").take(240)}")
        }
        return json
    }

    private suspend fun revertReason(txHash: String, receipt: JSONObject): String? {
        val tx = diagnostic {
            request("eth_getTransactionByHash", JSONArray().put(txHash)).optJSONObject("result")
        } ?: return null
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
        val response = diagnostic {
            requestAllowingRpcError("eth_call", JSONArray().put(call).put(blockTag))
        } ?: return null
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
        diagnostic { failureResolver.resolve(txHash, receipt.toString()) }
            ?.takeIf { it.isNotBlank() }

    private fun decodeStandardRevert(hex: String): String? {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        if (clean.isBlank()) return null
        if (!clean.startsWith("08c379a0", ignoreCase = true) || clean.length < 136) return null
        val bytes = diagnostic { Hex.decode(clean) } ?: return null
        if (bytes.size < 68 || Hex.encode(bytes.copyOfRange(0, 4)) != "08c379a0") {
            return null
        }
        val start = 68
        val offset = BigInteger(1, bytes.copyOfRange(4, 36))
        val length = BigInteger(1, bytes.copyOfRange(36, 68))
        if (offset != BigInteger.valueOf(32) || length > BigInteger.valueOf((bytes.size - start).toLong())) return null
        return bytes.copyOfRange(start, start + length.toInt().coerceAtMost(512)).toString(Charsets.UTF_8)
    }

    private fun String.isInformativeRevertData(): Boolean {
        val clean = trim().removePrefix("0x").removePrefix("0X")
        return clean.isNotBlank() && clean != "0" && clean.any { it != '0' }
    }

    private suspend fun waitForReceipt(txHash: String): JSONObject? {
        repeat(receiptPolls) {
            minedReceipt(txHash)?.let { receipt -> return receipt }
            if (it + 1 < receiptPolls) delay(receiptPollDelayMillis)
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
        takeIf { it.isNotBlank() }?.quantityLong()

    private fun String.quantityLong(): Long = hexToBigInteger().also { require(it.bitLength() <= 63) }.toLong()

    private fun String.hexToBigInteger(): BigInteger {
        require(QUANTITY.matches(this)) { "Invalid EVM quantity" }
        return BigInteger(substring(2), 16)
    }

    private inline fun <T> diagnostic(block: () -> T): T? =
        try { block() } catch (error: CancellationException) { throw error } catch (_: Exception) { null }

    private companion object {
        val QUANTITY = Regex("0x(?:0|[1-9a-fA-F][0-9a-fA-F]{0,63})")
        val TX_HASH = Regex("0x[0-9a-fA-F]{64}")
    }
}
