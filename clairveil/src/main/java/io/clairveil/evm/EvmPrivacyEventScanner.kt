package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.Hex
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.ScanCursor
import io.clairveil.core.ScanPage
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.shouldFallbackFromScanEvents
import io.clairveil.cosmos.toCosmosScanCursor
import io.clairveil.cosmos.toScanPage
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val EVM_RPC_MAX_LOG_BLOCK_DISTANCE = 9_999L
private const val REST_TX_SEARCH_TIMEOUT_MS = 30_000
private const val REST_TX_SEARCH_COMPLETE_PAGE_TOKEN = "evm-rest-tx-search-complete"

public interface EvmPrivacyEventScanner {
    public suspend fun scanEvents(cursor: ScanCursor): ScanPage
}

public class DefaultEvmPrivacyEventScanner(
    private val config: ClairveilEvmConfig,
    private val rpc: EvmRpcClient,
    private val api: ClairveilCosmosApi
) : EvmPrivacyEventScanner {
    override suspend fun scanEvents(cursor: ScanCursor): ScanPage {
        ensurePrivacyDeployment("note scan")
        val latest = rpc.getBlockNumber()
        val fromBlock = maxOf(cursor.heightOrBlock, config.deploymentBlock)
        if (fromBlock > latest) {
            return ScanPage(events = emptyList(), nextCursor = null, hasMore = false)
        }

        val scanEventsPage = runCatching { scanRestProjectionEvents(cursor, fromBlock) }
            .recoverCatching { error ->
                if (error.shouldFallbackFromScanEvents()) {
                    null
                } else {
                    throw error
                }
            }
            .getOrThrow()
        if (scanEventsPage != null) {
            return scanEventsPage
        }

        val restPage = runCatching { scanRestPrivacyEvents(cursor, fromBlock) }.getOrNull()
        if (restPage != null && (restPage.events.isNotEmpty() || restPage.nextCursor != null)) {
            return restPage
        }
        val logPage = runCatching { scanEvmLogs(cursor, latest, fromBlock) }.getOrNull()
        if (logPage != null && logPage.events.isNotEmpty()) {
            return logPage
        }
        return scanRestPrecompileTransactions(cursor, fromBlock, latest)
    }

    private suspend fun scanRestProjectionEvents(cursor: ScanCursor, fromBlock: Long): ScanPage {
        val projectionCursor = cursor.forDeploymentStart(fromBlock)
        return api.getScanEvents(projectionCursor.toCosmosScanCursor()).toScanPage()
    }

    private suspend fun scanRestPrivacyEvents(cursor: ScanCursor, fromBlock: Long): ScanPage {
        val page = api.getEvents(
            cursor.copy(heightOrBlock = (fromBlock - 1L).coerceAtLeast(0L)).toCosmosScanCursor()
        )
        return ScanPage(
            events = page.events,
            nextCursor = page.nextCursor?.let {
                ScanCursor(
                    chainId = config.chainId,
                    heightOrBlock = it.height,
                    pageToken = it.pageKey,
                    limit = it.limit,
                    sequence = it.sequence,
                    eventTypes = it.eventTypes
                )
            },
            hasMore = page.nextCursor != null
        )
    }

    private fun ScanCursor.forDeploymentStart(fromBlock: Long): ScanCursor {
        val startsBeforeDeployment = heightOrBlock <= config.deploymentBlock && sequence == 0L
        return if (startsBeforeDeployment) {
            copy(heightOrBlock = (fromBlock - 1L).coerceAtLeast(0L))
        } else {
            this
        }
    }

    private suspend fun scanEvmLogs(cursor: ScanCursor, latest: Long, fromBlock: Long): ScanPage {
        val blockRange = config.scanBlockRange.coerceAtMost(EVM_RPC_MAX_LOG_BLOCK_DISTANCE)
        val toBlock = minOf(latest, fromBlock + blockRange - 1)
        val logs = rpc.getLogs(
            EvmLogRequest(
                fromBlock = fromBlock,
                toBlock = toBlock,
                address = config.privacyPrecompileAddress
            )
        )
        return ScanPage(
            events = logs.mapNotNull { log -> log.toNormalizedPrivacyEvent() },
            nextCursor = ScanCursor(
                chainId = config.chainId,
                heightOrBlock = toBlock + 1,
                limit = cursor.limit
            ),
            hasMore = toBlock < latest
        )
    }

    private fun scanRestPrecompileTransactions(cursor: ScanCursor, fromBlock: Long, latest: Long): ScanPage {
        val afterHeight = (fromBlock - 1L).coerceAtLeast(0L)
        val query = buildString {
            append("ethereum_tx.recipient='")
            append(config.privacyPrecompileAddress.lowercase())
            append("' AND tx.height>")
            append(afterHeight)
            append(" AND tx.height<=")
            append(latest)
        }
        val response = JSONObject(readRestTxSearch(query, cursor.limit))
        val txResponses = response.optJSONArray("tx_responses") ?: JSONArray()
        val fallbackTxs = response.optJSONArray("txs") ?: JSONArray()
        val events = mutableListOf<NormalizedPrivacyEvent>()

        for (index in 0 until txResponses.length()) {
            val txResponse = txResponses.optJSONObject(index) ?: continue
            if (txResponse.optInt("code", 0) != 0) continue

            val height = txResponse.optString("height", "").toLongOrNull() ?: continue
            val txHash = txResponse.ethereumTxHash()
                ?: txResponse.optString("txhash", txResponse.optString("tx_hash", "")).takeIf { it.isNotBlank() }
                ?: continue
            val messages = txResponse.evmMessages()
                ?: fallbackTxs.optJSONObject(index)?.evmMessages()
                ?: JSONArray()

            for (messageIndex in 0 until messages.length()) {
                val message = messages.optJSONObject(messageIndex) ?: continue
                val raw = message.optString("raw", "").takeIf { it.isNotBlank() } ?: continue
                val rawBytes = runCatching { Hex.decode(raw) }.getOrNull() ?: continue
                decodePrivacyCallFromRawTx(rawBytes)?.toNormalizedEvents(
                    height = height,
                    txHash = txHash
                )?.let(events::addAll)
            }
        }

        return ScanPage(
            events = events,
            nextCursor = if (events.isEmpty()) {
                null
            } else {
                ScanCursor(
                    chainId = config.chainId,
                    heightOrBlock = latest + 1L,
                    pageToken = REST_TX_SEARCH_COMPLETE_PAGE_TOKEN,
                    limit = cursor.limit
                )
            },
            hasMore = false
        )
    }

    private fun readRestTxSearch(query: String, limit: Int?): String {
        val safeLimit = limit?.takeIf { it > 0 } ?: 100
        val url = buildString {
            append(config.restEndpoint.trimEnd('/'))
            append("/cosmos/tx/v1beta1/txs?query=")
            append(urlEncode(query))
            append("&pagination.limit=")
            append(safeLimit)
            append("&order_by=ORDER_BY_ASC")
        }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = REST_TX_SEARCH_TIMEOUT_MS
            readTimeout = REST_TX_SEARCH_TIMEOUT_MS
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "REST tx search failed with HTTP $code: ${body.take(240)}"
                )
            }
            body
        } catch (error: ClairveilException) {
            throw error
        } catch (error: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "REST tx search failed: ${error.message ?: error::class.java.simpleName}",
                error
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun decodePrivacyCallFromRawTx(rawTx: ByteArray): ClairveilEvmPrivacyCall? {
        val candidates = listOf(
            rawTx.indexOf(ClairveilEvmPrecompileAbi.depositSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.legacyDepositSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.depositWithProofSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.transferSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.transferWithAuthorizationSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.legacyTransferSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.withdrawSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.withdrawWithAuthorizationSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.legacyWithdrawSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.batchTransferSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.batchTransferWithAuthorizationSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.singleProofBatchTransferSelector),
            rawTx.indexOf(ClairveilEvmPrecompileAbi.singleProofBatchTransferWithAuthorizationSelector)
        )
            .filter { it >= 0 }
            .sorted()
        for (offset in candidates) {
            val callData = rawTx.copyOfRange(offset, rawTx.size)
            val call = runCatching { ClairveilEvmPrivacyCallDecoder.decode(callData) }.getOrNull()
            if (call != null) return call
        }
        return null
    }

    private fun ClairveilEvmPrivacyCall.toNormalizedEvents(height: Long, txHash: String): List<NormalizedPrivacyEvent> =
        when (this) {
            is ClairveilEvmPrivacyCall.Deposit -> listOf(
                NormalizedPrivacyEvent.Deposit(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitment = noteCommitment,
                    encryptedNote = encryptedNote
                )
            )
            is ClairveilEvmPrivacyCall.Transfer -> listOf(toNormalizedTransfer(height, txHash))
            is ClairveilEvmPrivacyCall.Withdraw -> listOf(
                NormalizedPrivacyEvent.ShieldedTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitments = emptyList(),
                    encryptedNotes = emptyList(),
                    nullifiers = listOf(nullifier)
                )
            )
            is ClairveilEvmPrivacyCall.SingleProofBatchTransfer -> listOf(
                NormalizedPrivacyEvent.BatchTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    nullifiers = nullifiers,
                    outputs = outputs.mapIndexed { index, output ->
                        io.clairveil.core.BatchTransferScanOutput(
                            outputIndex = index,
                            messageOutput = output
                        )
                    },
                    auditKeyId = auditKeyId,
                    auditKeyEpoch = auditKeyEpoch,
                    auditTargetPubKey = auditDisclosureTargetPubKey
                )
            )
            is ClairveilEvmPrivacyCall.BatchTransfer -> transfers.map { it.toNormalizedTransfer(height, txHash) }
        }

    private fun ClairveilEvmPrivacyCall.Transfer.toNormalizedTransfer(
        height: Long,
        txHash: String
    ): NormalizedPrivacyEvent.ShieldedTransfer = NormalizedPrivacyEvent.ShieldedTransfer(
        heightOrBlock = height,
        txHash = txHash,
        commitments = commitments,
        encryptedNotes = encryptedNotes,
        nullifiers = nullifiers,
        userPrivacyPolicy = userPrivacyPolicy,
        userDisclosureMode = userDisclosureMode,
        preparedUserDisclosure = preparedUserDisclosure,
        preparedAuditDisclosure = preparedAuditDisclosure,
        preparedSelfViewDisclosure = preparedSelfViewDisclosure
    )

    private fun JSONObject.evmMessages(): JSONArray? =
        optJSONObject("tx")
            ?.optJSONObject("body")
            ?.optJSONArray("messages")
            ?: optJSONObject("body")?.optJSONArray("messages")

    private fun JSONObject.ethereumTxHash(): String? {
        val events = optJSONArray("events") ?: return null
        for (eventIndex in 0 until events.length()) {
            val event = events.optJSONObject(eventIndex) ?: continue
            if (event.optString("type") != "ethereum_tx") continue
            val attributes = event.optJSONArray("attributes") ?: continue
            for (attributeIndex in 0 until attributes.length()) {
                val attribute = attributes.optJSONObject(attributeIndex) ?: continue
                if (attribute.optString("key") == "ethereumTxHash") {
                    return attribute.optString("value", "").takeIf { it.isNotBlank() }
                }
            }
        }
        return null
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > size) return -1
        for (start in 0..(size - needle.size)) {
            var matched = true
            for (index in needle.indices) {
                if (this[start + index] != needle[index]) {
                    matched = false
                    break
                }
            }
            if (matched) return start
        }
        return -1
    }

    private suspend fun EvmLogEntry.toNormalizedPrivacyEvent(): NormalizedPrivacyEvent? {
        val event = ClairveilEvmPrivacyEventDecoder.decode(this) ?: return null
        val txHash = transactionHash?.takeIf { it.isNotBlank() }
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Clairveil EVM privacy log is missing transactionHash")
        val txInput = rpc.getTransactionInput(txHash)
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Clairveil EVM privacy tx $txHash is missing input data")
        val call = ClairveilEvmPrivacyCallDecoder.decode(txInput)
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Clairveil EVM privacy tx $txHash does not match the privacy precompile ABI")
        val height = blockNumber ?: 0L
        return when (event) {
            is ClairveilEvmPrivacyEvent.Deposit -> {
                val deposit = call as? ClairveilEvmPrivacyCall.Deposit
                    ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Deposit log did not come from a deposit call")
                if (event.noteCommitment.size == Bytes32.SIZE && Bytes32.from(event.noteCommitment) != deposit.noteCommitment) {
                    throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Deposit log commitment does not match transaction input")
                }
                NormalizedPrivacyEvent.Deposit(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitment = deposit.noteCommitment,
                    encryptedNote = deposit.encryptedNote
                )
            }
            is ClairveilEvmPrivacyEvent.Transfer -> {
                val transfer = call as? ClairveilEvmPrivacyCall.Transfer
                    ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Transfer log did not come from a transfer call")
                NormalizedPrivacyEvent.ShieldedTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitments = transfer.commitments,
                    encryptedNotes = transfer.encryptedNotes,
                    nullifiers = transfer.nullifiers,
                    userPrivacyPolicy = transfer.userPrivacyPolicy,
                    userDisclosureMode = transfer.userDisclosureMode,
                    preparedUserDisclosure = transfer.preparedUserDisclosure,
                    preparedAuditDisclosure = transfer.preparedAuditDisclosure,
                    preparedSelfViewDisclosure = transfer.preparedSelfViewDisclosure
                )
            }
            is ClairveilEvmPrivacyEvent.Withdraw -> {
                val withdraw = call as? ClairveilEvmPrivacyCall.Withdraw
                    ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Withdraw log did not come from a withdraw call")
                NormalizedPrivacyEvent.ShieldedTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    commitments = emptyList(),
                    encryptedNotes = emptyList(),
                    nullifiers = listOf(withdraw.nullifier)
                )
            }
            is ClairveilEvmPrivacyEvent.SingleProofBatchTransfer -> {
                val batch = call as? ClairveilEvmPrivacyCall.SingleProofBatchTransfer
                    ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Batch transfer log did not come from a singleProofBatchTransfer call")
                NormalizedPrivacyEvent.BatchTransfer(
                    heightOrBlock = height,
                    txHash = txHash,
                    nullifiers = batch.nullifiers,
                    outputs = batch.outputs.mapIndexed { index, output ->
                        io.clairveil.core.BatchTransferScanOutput(
                            outputIndex = index,
                            messageOutput = output
                        )
                    },
                    auditKeyId = batch.auditKeyId,
                    auditKeyEpoch = batch.auditKeyEpoch,
                    auditTargetPubKey = batch.auditDisclosureTargetPubKey,
                    effectId = event.requestHash.toByteArray()
                )
            }
            is ClairveilEvmPrivacyEvent.BatchTransferItem -> {
                val batch = call as? ClairveilEvmPrivacyCall.BatchTransfer
                    ?: throw ClairveilException(
                        ClairveilErrorCode.MALFORMED_RESPONSE,
                        "Batch transfer item log did not come from a direct batchTransfer call"
                    )
                if (event.batchId != batch.batchId) {
                    throw ClairveilException(
                        ClairveilErrorCode.MALFORMED_RESPONSE,
                        "Batch transfer item log batchId does not match transaction input"
                    )
                }
                val itemIndex = event.itemIndex.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                if (itemIndex == null || itemIndex !in batch.transfers.indices) {
                    throw ClairveilException(
                        ClairveilErrorCode.MALFORMED_RESPONSE,
                        "Batch transfer item log index ${event.itemIndex} is outside transaction input"
                    )
                }
                val transfer = batch.transfers[itemIndex]
                if (event.root.isNotEmpty() && !event.root.contentEquals(transfer.root.toByteArray())) {
                    throw ClairveilException(
                        ClairveilErrorCode.MALFORMED_RESPONSE,
                        "Batch transfer item log root does not match transaction input"
                    )
                }
                transfer.toNormalizedTransfer(height, txHash)
            }
        }
    }

    private suspend fun ensurePrivacyDeployment(operation: String) {
        if (!config.requirePrivacyDeploymentSignal) return
        val report = runCatching { api.getChainReport() }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy $operation requires a deployed Clairveil privacy module, but chain capability probing failed: ${error.message}",
                error
            )
        }
        if (!report.hasPrivacyDeploymentSignal) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy $operation is not deployed on this endpoint. " +
                    "No Clairveil module was found in node_info and /clairveil/privacy/v1 queries are unavailable; refusing to send or scan privacy calldata for ${config.privacyPrecompileAddress}."
            )
        }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
