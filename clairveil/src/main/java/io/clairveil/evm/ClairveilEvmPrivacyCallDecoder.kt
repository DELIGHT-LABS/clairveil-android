package io.clairveil.evm

import io.clairveil.core.BatchTransferMessageOutput
import io.clairveil.core.Bytes32
import io.clairveil.core.EncryptedNote
import io.clairveil.core.PreparedDisclosure

public object ClairveilEvmPrivacyCallDecoder {
    public fun decode(data: ByteArray): ClairveilEvmPrivacyCall? = when {
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.depositSelector) -> decodeDeposit(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.legacyDepositSelector) -> decodeLegacyDeposit(data, hasProof = false)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.depositWithProofSelector) -> decodeLegacyDeposit(data, hasProof = true)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.transferSelector) -> decodeTransfer(data, legacy = false)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.transferWithAuthorizationSelector) ->
            decodeTransferWithAuthorization(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.legacyTransferSelector) -> decodeTransfer(data, legacy = true)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.withdrawSelector) -> decodeWithdraw(data, legacy = false)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.withdrawWithAuthorizationSelector) ->
            decodeWithdrawWithAuthorization(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.legacyWithdrawSelector) -> decodeWithdraw(data, legacy = true)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.batchTransferSelector) -> decodeBatchTransfer(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.batchTransferWithAuthorizationSelector) ->
            decodeBatchTransferWithAuthorization(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.singleProofBatchTransferSelector) -> decodeSingleProofBatchTransfer(data)
        EvmAbi.matchesSelector(data, ClairveilEvmPrecompileAbi.singleProofBatchTransferWithAuthorizationSelector) ->
            decodeSingleProofBatchTransferWithAuthorization(data)
        else -> null
    }

    private fun decodeDeposit(data: ByteArray): ClairveilEvmPrivacyCall.Deposit {
        val tupleBase = EvmAbi.functionTupleBase(data, ClairveilEvmPrecompileAbi.depositSelector)
        return ClairveilEvmPrivacyCall.Deposit(
            amount = "",
            noteCommitment = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 0)),
            encryptedNote = EncryptedNote.fromBytes(EvmAbi.bytesComponent(data, tupleBase, 1)),
            proofBytes = EvmAbi.bytesComponent(data, tupleBase, 2)
        )
    }

    private fun decodeLegacyDeposit(data: ByteArray, hasProof: Boolean): ClairveilEvmPrivacyCall.Deposit {
        val selector = if (hasProof) {
            ClairveilEvmPrecompileAbi.depositWithProofSelector
        } else {
            ClairveilEvmPrecompileAbi.legacyDepositSelector
        }
        val tupleBase = EvmAbi.functionTupleBase(data, selector)
        return ClairveilEvmPrivacyCall.Deposit(
            amount = EvmAbi.stringComponent(data, tupleBase, 0),
            noteCommitment = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            encryptedNote = EncryptedNote.fromBytes(EvmAbi.bytesComponent(data, tupleBase, 2)),
            proofBytes = if (hasProof) EvmAbi.bytesComponent(data, tupleBase, 3) else ByteArray(0)
        )
    }

    private fun decodeTransfer(data: ByteArray, legacy: Boolean): ClairveilEvmPrivacyCall.Transfer {
        val selector = if (legacy) {
            ClairveilEvmPrecompileAbi.legacyTransferSelector
        } else {
            ClairveilEvmPrecompileAbi.transferSelector
        }
        val tupleBase = EvmAbi.functionTupleBase(data, selector)
        return decodeTransferTuple(data, tupleBase, legacy = legacy, authorization = null)
    }

    private fun decodeTransferWithAuthorization(data: ByteArray): ClairveilEvmPrivacyCall.Transfer {
        val tupleBase = EvmAbi.functionArgumentTupleBase(
            data = data,
            selector = ClairveilEvmPrecompileAbi.transferWithAuthorizationSelector,
            argumentIndex = 0
        )
        val authorizationBase = EvmAbi.functionArgumentTupleBase(
            data = data,
            selector = ClairveilEvmPrecompileAbi.transferWithAuthorizationSelector,
            argumentIndex = 1
        )
        return decodeTransferTuple(
            data = data,
            tupleBase = tupleBase,
            legacy = false,
            authorization = decodeAuthorization(data, authorizationBase)
        )
    }

    private fun decodeTransferTuple(
        data: ByteArray,
        tupleBase: Int,
        legacy: Boolean,
        authorization: EvmPrivacyActionAuthorization?
    ): ClairveilEvmPrivacyCall.Transfer =
        ClairveilEvmPrivacyCall.Transfer(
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
            ),
            preparedSelfViewDisclosure = if (legacy) {
                PreparedDisclosure(digest = null)
            } else {
                PreparedDisclosure(
                    digest = EvmAbi.bytesComponent(data, tupleBase, 14).toBytes32OrNull(),
                    payload = EvmAbi.bytesComponent(data, tupleBase, 15)
                )
            },
            authorization = authorization
        )

    private fun decodeWithdraw(data: ByteArray, legacy: Boolean): ClairveilEvmPrivacyCall.Withdraw {
        val selector = if (legacy) {
            ClairveilEvmPrecompileAbi.legacyWithdrawSelector
        } else {
            ClairveilEvmPrecompileAbi.withdrawSelector
        }
        val tupleBase = EvmAbi.functionTupleBase(data, selector)
        return decodeWithdrawTuple(data, tupleBase, authorization = null)
    }

    private fun decodeWithdrawWithAuthorization(data: ByteArray): ClairveilEvmPrivacyCall.Withdraw {
        val tupleBase = EvmAbi.functionArgumentTupleBase(
            data = data,
            selector = ClairveilEvmPrecompileAbi.withdrawWithAuthorizationSelector,
            argumentIndex = 0
        )
        val authorizationBase = EvmAbi.functionArgumentTupleBase(
            data = data,
            selector = ClairveilEvmPrecompileAbi.withdrawWithAuthorizationSelector,
            argumentIndex = 1
        )
        return decodeWithdrawTuple(data, tupleBase, authorization = decodeAuthorization(data, authorizationBase))
    }

    private fun decodeWithdrawTuple(
        data: ByteArray,
        tupleBase: Int,
        authorization: EvmPrivacyActionAuthorization?
    ): ClairveilEvmPrivacyCall.Withdraw =
        ClairveilEvmPrivacyCall.Withdraw(
            root = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            nullifier = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 2)),
            authorization = authorization
        )

    private fun decodeBatchTransfer(data: ByteArray): ClairveilEvmPrivacyCall.BatchTransfer {
        val selector = ClairveilEvmPrecompileAbi.batchTransferSelector
        val itemBases = EvmAbi.functionTupleArrayElementBases(data, selector, argumentIndex = 1)
        return ClairveilEvmPrivacyCall.BatchTransfer(
            batchId = Bytes32.from(EvmAbi.functionBytes32Argument(data, selector, argumentIndex = 0)),
            transfers = itemBases.map { itemBase ->
                decodeTransferTuple(data, itemBase, legacy = false, authorization = null)
            }
        )
    }

    private fun decodeBatchTransferWithAuthorization(data: ByteArray): ClairveilEvmPrivacyCall.BatchTransfer {
        val selector = ClairveilEvmPrecompileAbi.batchTransferWithAuthorizationSelector
        val itemBases = EvmAbi.functionTupleArrayElementBases(data, selector, argumentIndex = 1)
        return ClairveilEvmPrivacyCall.BatchTransfer(
            batchId = Bytes32.from(EvmAbi.functionBytes32Argument(data, selector, argumentIndex = 0)),
            transfers = itemBases.map { itemBase ->
                val transferBase = EvmAbi.tupleComponentBase(data, itemBase, componentIndex = 0)
                val authorizationBase = EvmAbi.tupleComponentBase(data, itemBase, componentIndex = 1)
                decodeTransferTuple(
                    data = data,
                    tupleBase = transferBase,
                    legacy = false,
                    authorization = decodeAuthorization(data, authorizationBase)
                )
            }
        )
    }

    private fun decodeSingleProofBatchTransfer(data: ByteArray): ClairveilEvmPrivacyCall.SingleProofBatchTransfer {
        val tupleBase = EvmAbi.functionTupleBase(data, ClairveilEvmPrecompileAbi.singleProofBatchTransferSelector)
        return decodeSingleProofBatchTransferTuple(data, tupleBase, authorization = null)
    }

    private fun decodeSingleProofBatchTransferWithAuthorization(data: ByteArray): ClairveilEvmPrivacyCall.SingleProofBatchTransfer {
        val tupleBase = EvmAbi.functionArgumentTupleBase(
            data = data,
            selector = ClairveilEvmPrecompileAbi.singleProofBatchTransferWithAuthorizationSelector,
            argumentIndex = 0
        )
        val authorizationBase = EvmAbi.functionArgumentTupleBase(
            data = data,
            selector = ClairveilEvmPrecompileAbi.singleProofBatchTransferWithAuthorizationSelector,
            argumentIndex = 1
        )
        return decodeSingleProofBatchTransferTuple(
            data = data,
            tupleBase = tupleBase,
            authorization = decodeAuthorization(data, authorizationBase)
        )
    }

    private fun decodeSingleProofBatchTransferTuple(
        data: ByteArray,
        tupleBase: Int,
        authorization: EvmPrivacyActionAuthorization?
    ): ClairveilEvmPrivacyCall.SingleProofBatchTransfer {
        val outputBases = EvmAbi.tupleArrayElementBases(data, tupleBase, 3)
        return ClairveilEvmPrivacyCall.SingleProofBatchTransfer(
            root = Bytes32.from(EvmAbi.bytesComponent(data, tupleBase, 1)),
            nullifiers = EvmAbi.bytesArrayComponent(data, tupleBase, 2).map(Bytes32::from),
            outputs = outputBases.map { outputBase ->
                BatchTransferMessageOutput(
                    commitment = Bytes32.from(EvmAbi.bytesComponent(data, outputBase, 0)),
                    cipherText = EvmAbi.bytesComponent(data, outputBase, 1),
                    viewTag = EvmAbi.bytesComponent(data, outputBase, 2),
                    userPrivacyPolicy = EvmAbi.uintComponent(data, outputBase, 3).toInt(),
                    userDisclosureMode = EvmAbi.uintComponent(data, outputBase, 4).toInt(),
                    userDisclosureDigest = EvmAbi.bytesComponent(data, outputBase, 5),
                    userDisclosureTargetPubKey = EvmAbi.bytesComponent(data, outputBase, 6),
                    userDisclosurePayload = EvmAbi.bytesComponent(data, outputBase, 7),
                    fullDisclosureDigest = EvmAbi.bytesComponent(data, outputBase, 8),
                    auditDisclosurePayload = EvmAbi.bytesComponent(data, outputBase, 9),
                    selfViewDisclosurePayload = EvmAbi.bytesComponent(data, outputBase, 10)
                )
            },
            auditKeyId = EvmAbi.stringComponent(data, tupleBase, 4),
            auditKeyEpoch = EvmAbi.uintComponent(data, tupleBase, 5).toLong(),
            auditDisclosureTargetPubKey = EvmAbi.bytesComponent(data, tupleBase, 6),
            expiresAtUnix = EvmAbi.uintComponent(data, tupleBase, 7).toLong(),
            authorization = authorization
        )
    }

    private fun decodeAuthorization(data: ByteArray, tupleBase: Int): EvmPrivacyActionAuthorization =
        EvmPrivacyActionAuthorization(
            effectiveSender = evmAddressHex(EvmAbi.addressComponent(data, tupleBase, 0)),
            executor = evmAddressHex(EvmAbi.addressComponent(data, tupleBase, 1)),
            nonce = EvmAbi.uintComponent(data, tupleBase, 2),
            deadline = EvmAbi.uintComponent(data, tupleBase, 3).toLong(),
            authorizationKind = EvmAbi.uintComponent(data, tupleBase, 4).toInt(),
            signature = EvmAbi.bytesComponent(data, tupleBase, 5)
        )

    private fun decodeTransferEncryptedNote(bytes: ByteArray): EncryptedNote =
        runCatching { EncryptedNote.fromEciesBytes(bytes) }.getOrElse { EncryptedNote.fromBytes(bytes) }

    private fun ByteArray.toBytes32OrNull(): Bytes32? =
        takeIf { it.isNotEmpty() }?.let(Bytes32::from)
}
