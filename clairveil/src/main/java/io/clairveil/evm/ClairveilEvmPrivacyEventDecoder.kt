package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.Hex

public object ClairveilEvmPrivacyEventDecoder {
    public fun decode(log: EvmLogEntry): ClairveilEvmPrivacyEvent? {
        val topic0 = log.topics.firstOrNull() ?: return null
        return when {
            topic0.contentEquals(ClairveilEvmPrecompileAbi.depositEventTopic) -> decodeDeposit(log)
            topic0.contentEquals(ClairveilEvmPrecompileAbi.transferEventTopic) -> decodeTransfer(log)
            topic0.contentEquals(ClairveilEvmPrecompileAbi.withdrawEventTopic) -> decodeWithdraw(log)
            topic0.contentEquals(ClairveilEvmPrecompileAbi.singleProofBatchTransferEventTopic) -> decodeSingleProofBatchTransfer(log)
            topic0.contentEquals(ClairveilEvmPrecompileAbi.batchTransferItemEventTopic) -> decodeBatchTransferItem(log)
            else -> null
        }
    }

    private fun decodeDeposit(log: EvmLogEntry): ClairveilEvmPrivacyEvent.Deposit {
        val caller = indexedAddress(log, 1)
        val operator = indexedAddress(log, 2)
        val values = EvmAbi.decodeStringAndBytes(log.data)
        return ClairveilEvmPrivacyEvent.Deposit(
            caller = caller,
            operator = operator,
            amount = values.first,
            noteCommitment = values.second
        )
    }

    private fun decodeTransfer(log: EvmLogEntry): ClairveilEvmPrivacyEvent.Transfer {
        return ClairveilEvmPrivacyEvent.Transfer(
            caller = indexedAddress(log, 1),
            operator = indexedAddress(log, 2),
            root = EvmAbi.decodeSingleBytes(log.data)
        )
    }

    private fun decodeWithdraw(log: EvmLogEntry): ClairveilEvmPrivacyEvent.Withdraw {
        return ClairveilEvmPrivacyEvent.Withdraw(
            caller = indexedAddress(log, 1),
            operator = indexedAddress(log, 2),
            recipient = indexedAddress(log, 3),
            amount = EvmAbi.decodeSingleString(log.data)
        )
    }

    private fun decodeSingleProofBatchTransfer(log: EvmLogEntry): ClairveilEvmPrivacyEvent.SingleProofBatchTransfer =
        ClairveilEvmPrivacyEvent.SingleProofBatchTransfer(
            caller = indexedAddress(log, 1),
            operator = indexedAddress(log, 2),
            requestHash = Bytes32.from(log.topics.getOrNull(3) ?: missingTopic(3)),
            root = EvmAbi.bytesDataComponent(log.data, 0),
            inputCount = EvmAbi.uintDataComponent(log.data, 1).toInt(),
            outputCount = EvmAbi.uintDataComponent(log.data, 2).toInt()
        )

    private fun decodeBatchTransferItem(log: EvmLogEntry): ClairveilEvmPrivacyEvent.BatchTransferItem =
        ClairveilEvmPrivacyEvent.BatchTransferItem(
            caller = indexedAddress(log, 1),
            operator = indexedAddress(log, 2),
            batchId = Bytes32.from(log.topics.getOrNull(3) ?: missingTopic(3)),
            itemIndex = EvmAbi.uintDataComponent(log.data, 0).toLong(),
            requestHash = Bytes32.from(EvmAbi.bytes32DataComponent(log.data, 1)),
            root = EvmAbi.bytesDataComponent(log.data, 2)
        )

    private fun indexedAddress(log: EvmLogEntry, index: Int): String {
        val topic = log.topics.getOrNull(index)
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "Missing indexed EVM event topic $index")
        if (topic.size != EvmAbi.WORD_SIZE) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "Indexed EVM topic must be 32 bytes")
        }
        return "0x" + Hex.encode(topic.copyOfRange(EvmAbi.WORD_SIZE - EVM_ADDRESS_SIZE, EvmAbi.WORD_SIZE))
    }

    private fun missingTopic(index: Int): ByteArray {
        throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "Missing indexed EVM event topic $index")
    }

    private const val EVM_ADDRESS_SIZE = 20
}
