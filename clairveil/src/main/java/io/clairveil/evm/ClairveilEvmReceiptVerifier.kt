package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.Hex
import io.clairveil.core.TxResult
import org.json.JSONObject
import java.math.BigInteger

public object ClairveilEvmReceiptVerifier {
    public fun requireDeposit(
        tx: TxResult,
        precompileAddress: String,
        expectedAmount: String,
        expectedCommitment: Bytes32
    ) {
        val event = decodedEvents(tx, precompileAddress)
            .filterIsInstance<ClairveilEvmPrivacyEvent.Deposit>()
            .firstOrNull {
                it.amount == expectedAmount && Bytes32.from(it.noteCommitment) == expectedCommitment
            }
        if (event == null) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Deposit receipt did not contain the expected PrivacyDeposit event; refusing to treat tx ${tx.txHash} as a shielded deposit"
            )
        }
    }

    public fun requireTransfer(
        tx: TxResult,
        precompileAddress: String,
        expectedRoot: Bytes32
    ) {
        val event = decodedEvents(tx, precompileAddress)
            .filterIsInstance<ClairveilEvmPrivacyEvent.Transfer>()
            .firstOrNull { Bytes32.from(it.root) == expectedRoot }
        if (event == null) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Transfer receipt did not contain the expected PrivacyTransfer event for root ${expectedRoot.toHex(prefix = true)}"
            )
        }
    }

    public fun requireWithdraw(
        tx: TxResult,
        precompileAddress: String,
        expectedAmount: String,
        expectedRecipient: String? = null
    ) {
        val normalizedRecipient = expectedRecipient?.lowercase()
        val event = decodedEvents(tx, precompileAddress)
            .filterIsInstance<ClairveilEvmPrivacyEvent.Withdraw>()
            .firstOrNull {
                it.amount == expectedAmount &&
                    (normalizedRecipient == null || it.recipient.lowercase() == normalizedRecipient)
            }
        if (event == null) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Withdraw receipt did not contain the expected PrivacyWithdraw event for $expectedAmount" +
                    expectedRecipient?.let { " to $it" }.orEmpty()
            )
        }
    }

    public fun requireSingleProofBatchTransfer(
        tx: TxResult,
        precompileAddress: String,
        expectedRoot: Bytes32,
        expectedInputCount: Int,
        expectedOutputCount: Int
    ) {
        val event = decodedEvents(tx, precompileAddress)
            .filterIsInstance<ClairveilEvmPrivacyEvent.SingleProofBatchTransfer>()
            .firstOrNull {
                Bytes32.from(it.root) == expectedRoot &&
                    it.inputCount == expectedInputCount &&
                    it.outputCount == expectedOutputCount
            }
        if (event == null) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Batch transfer receipt did not contain the expected PrivacySingleProofBatchTransfer event"
            )
        }
    }

    public fun requireDirectBatchTransfer(
        tx: TxResult,
        precompileAddress: String,
        expectedBatchId: Bytes32,
        expectedRoots: List<Bytes32>
    ) {
        val events = decodedEvents(tx, precompileAddress)
            .filterIsInstance<ClairveilEvmPrivacyEvent.BatchTransferItem>()
            .filter { it.batchId == expectedBatchId }
            .associateBy { it.itemIndex }
        val complete = expectedRoots.indices.all { index ->
            events[index.toLong()]?.root?.let(Bytes32::from) == expectedRoots[index]
        }
        if (!complete || events.size != expectedRoots.size) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Direct batch transfer receipt did not contain exactly one matching item event per request"
            )
        }
    }

    private fun decodedEvents(tx: TxResult, precompileAddress: String): List<ClairveilEvmPrivacyEvent> =
        receiptLogs(tx.rawResponse, precompileAddress).mapNotNull(ClairveilEvmPrivacyEventDecoder::decode)

    private fun receiptLogs(rawResponse: String?, precompileAddress: String): List<EvmLogEntry> {
        if (rawResponse.isNullOrBlank()) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "EVM transaction receipt is missing; cannot verify Clairveil EVM privacy precompile events"
            )
        }
        val json = runCatching { JSONObject(rawResponse) }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "EVM transaction receipt is not valid JSON: ${error.message}",
                error
            )
        }
        val receipt = json.optJSONObject("result") ?: json
        val logs = receipt.optJSONArray("logs")
            ?: throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "EVM transaction receipt does not include logs; cannot verify Clairveil EVM privacy precompile events"
            )
        val normalizedAddress = precompileAddress.lowercase()
        return (0 until logs.length())
            .mapNotNull { index -> logs.optJSONObject(index) }
            .mapNotNull { log ->
                val address = log.optString("address").takeIf { it.isNotBlank() }
                if (address != null && address.lowercase() != normalizedAddress) return@mapNotNull null
                EvmLogEntry(
                    address = address,
                    topics = log.optJSONArray("topics")?.let { topics ->
                        (0 until topics.length()).map { topicIndex -> Hex.decode(topics.getString(topicIndex)) }
                    }.orEmpty(),
                    data = Hex.decode(log.optString("data").ifBlank { "0x" }),
                    blockNumber = log.optString("blockNumber").hexToLongOrNull(),
                    transactionHash = log.optString("transactionHash").takeIf { it.isNotBlank() },
                    logIndex = log.optString("logIndex").hexToLongOrNull()
                )
            }
    }

    private fun String.hexToLongOrNull(): Long? =
        takeIf { it.isNotBlank() }?.let {
            runCatching {
                BigInteger(it.removePrefix("0x").removePrefix("0X").ifBlank { "0" }, 16).toLong()
            }.getOrNull()
        }
}
