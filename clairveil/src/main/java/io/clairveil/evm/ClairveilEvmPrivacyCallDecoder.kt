package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.EncryptedNote

public object ClairveilEvmPrivacyCallDecoder {
    public fun decode(data: ByteArray): ClairveilEvmPrivacyCall? = when {
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.depositSelector) -> decodeDeposit(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.transferSelector) -> decodeTransfer(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.withdrawSelector) -> decodeWithdraw(data)
        else -> null
    }

    private fun decodeDeposit(data: ByteArray): ClairveilEvmPrivacyCall.Deposit {
        val tupleBase = EvmAbi.functionTupleBase(data, ClairveilEvmPrecompileAbi.depositSelector)
        return ClairveilEvmPrivacyCall.Deposit(
            amount = EvmAbi.stringComponent(data, tupleBase, 0),
            noteCommitment = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            encryptedNote = EncryptedNote.fromBytes(EvmAbi.bytesComponent(data, tupleBase, 2))
        )
    }

    private fun decodeTransfer(data: ByteArray): ClairveilEvmPrivacyCall.Transfer {
        val tupleBase = EvmAbi.functionTupleBase(data, ClairveilEvmPrecompileAbi.transferSelector)
        return ClairveilEvmPrivacyCall.Transfer(
            root = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            nullifiers = EvmAbi.bytesArrayComponent(data, tupleBase, 2).map(Bytes32::from),
            commitments = EvmAbi.bytesArrayComponent(data, tupleBase, 3).map(Bytes32::from),
            encryptedNotes = EvmAbi.bytesArrayComponent(data, tupleBase, 4).map(::decodeTransferEncryptedNote)
        )
    }

    private fun decodeWithdraw(data: ByteArray): ClairveilEvmPrivacyCall.Withdraw {
        val tupleBase = EvmAbi.functionTupleBase(data, ClairveilEvmPrecompileAbi.withdrawSelector)
        return ClairveilEvmPrivacyCall.Withdraw(
            root = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            nullifier = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 2))
        )
    }

    private fun decodeTransferEncryptedNote(bytes: ByteArray): EncryptedNote =
        runCatching { EncryptedNote.fromEciesBytes(bytes) }.getOrElse { EncryptedNote.fromBytes(bytes) }
}
