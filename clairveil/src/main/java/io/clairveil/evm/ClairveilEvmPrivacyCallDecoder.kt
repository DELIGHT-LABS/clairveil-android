package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.EncryptedNote
import io.clairveil.core.PreparedDisclosure

public object ClairveilEvmPrivacyCallDecoder {
    public fun decode(data: ByteArray): ClairveilEvmPrivacyCall? = when {
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.depositSelector) -> decodeDeposit(data, hasProof = false)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.depositWithProofSelector) -> decodeDeposit(data, hasProof = true)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.transferSelector) -> decodeTransfer(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.withdrawSelector) -> decodeWithdraw(data)
        else -> null
    }

    private fun decodeDeposit(data: ByteArray, hasProof: Boolean): ClairveilEvmPrivacyCall.Deposit {
        val selector = if (hasProof) {
            ClairveilEvmPrecompileAbi.depositWithProofSelector
        } else {
            ClairveilEvmPrecompileAbi.depositSelector
        }
        val tupleBase = EvmAbi.functionTupleBase(data, selector)
        return ClairveilEvmPrivacyCall.Deposit(
            amount = EvmAbi.stringComponent(data, tupleBase, 0),
            noteCommitment = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            encryptedNote = EncryptedNote.fromBytes(EvmAbi.bytesComponent(data, tupleBase, 2)),
            proofBytes = if (hasProof) EvmAbi.bytesComponent(data, tupleBase, 3) else ByteArray(0)
        )
    }

    private fun decodeTransfer(data: ByteArray): ClairveilEvmPrivacyCall.Transfer {
        val tupleBase = EvmAbi.functionTupleBase(data, ClairveilEvmPrecompileAbi.transferSelector)
        return ClairveilEvmPrivacyCall.Transfer(
            root = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            nullifiers = EvmAbi.bytesArrayComponent(data, tupleBase, 2).map(Bytes32::from),
            commitments = EvmAbi.bytesArrayComponent(data, tupleBase, 3).map(Bytes32::from),
            encryptedNotes = EvmAbi.bytesArrayComponent(data, tupleBase, 4).map(::decodeTransferEncryptedNote),
            viewTags = EvmAbi.bytesArrayComponent(data, tupleBase, 5),
            userPrivacyPolicy = EvmAbi.uintComponent(data, tupleBase, 6).toInt(),
            userDisclosureMode = EvmAbi.uintComponent(data, tupleBase, 8).toInt(),
            preparedUserDisclosure = PreparedDisclosure(
                digest = EvmAbi.bytesComponent(data, tupleBase, 7).toBytes32OrNull(),
                targetPubKey = EvmAbi.bytesComponent(data, tupleBase, 9),
                payload = EvmAbi.bytesComponent(data, tupleBase, 10)
            ),
            preparedAuditDisclosure = PreparedDisclosure(
                digest = EvmAbi.bytesComponent(data, tupleBase, 11).toBytes32OrNull(),
                targetPubKey = EvmAbi.bytesComponent(data, tupleBase, 12),
                payload = EvmAbi.bytesComponent(data, tupleBase, 13)
            )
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

    private fun ByteArray.toBytes32OrNull(): Bytes32? =
        takeIf { it.isNotEmpty() }?.let(Bytes32::from)
}
