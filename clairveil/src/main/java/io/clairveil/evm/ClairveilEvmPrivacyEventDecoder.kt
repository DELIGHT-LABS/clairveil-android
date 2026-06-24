package io.clairveil.evm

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
            else -> null
        }
    }

    private fun decodeDeposit(log: EvmLogEntry): ClairveilEvmPrivacyEvent.Deposit {
        val caller = indexedAddress(log, 1)
        val values = EvmAbi.decodeStringAndBytes(log.data)
        return ClairveilEvmPrivacyEvent.Deposit(
            caller = caller,
            amount = values.first,
            noteCommitment = values.second
        )
    }

    private fun decodeTransfer(log: EvmLogEntry): ClairveilEvmPrivacyEvent.Transfer {
        return ClairveilEvmPrivacyEvent.Transfer(
            caller = indexedAddress(log, 1),
            root = EvmAbi.decodeSingleBytes(log.data)
        )
    }

    private fun decodeWithdraw(log: EvmLogEntry): ClairveilEvmPrivacyEvent.Withdraw {
        return ClairveilEvmPrivacyEvent.Withdraw(
            caller = indexedAddress(log, 1),
            recipient = indexedAddress(log, 2),
            amount = EvmAbi.decodeSingleString(log.data)
        )
    }

    private fun indexedAddress(log: EvmLogEntry, index: Int): String {
        val topic = log.topics.getOrNull(index)
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "Missing indexed EVM event topic $index")
        if (topic.size != EvmAbi.WORD_SIZE) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "Indexed EVM topic must be 32 bytes")
        }
        return "0x" + Hex.encode(topic.copyOfRange(EvmAbi.WORD_SIZE - EVM_ADDRESS_SIZE, EvmAbi.WORD_SIZE))
    }

    private const val EVM_ADDRESS_SIZE = 20
}
