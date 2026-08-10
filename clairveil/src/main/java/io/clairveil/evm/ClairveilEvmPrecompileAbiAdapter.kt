package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.PreparedBatchTransferPayload
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload
import io.clairveil.core.protocolEncryptedNote
import io.clairveil.core.protocolNewNoteCommitment
import java.math.BigInteger

public class ClairveilEvmPrecompileAbiAdapter(
    private val precompileAddress: String = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
    @Suppress("unused")
    private val depositProofAbiEnabled: Boolean = true
) : ClairveilPrivacyAbiAdapter {
    override fun encodeDeposit(request: DepositSubmitRequest): EvmCall {
        if (!request.hasProof) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Deposit proof bytes are required by the current Clairveil EVM deposit ABI"
            )
        }
        val tuple = EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.BytesValue(request.commitment.toByteArray()),
                EvmAbi.Value.BytesValue(request.encryptedNote.toByteArray()),
                EvmAbi.Value.BytesValue(request.proofBytes)
            )
        )
        return EvmCall(
            to = precompileAddress,
            valueWei = request.amount.value.toString(),
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.DEPOSIT_SIGNATURE, tuple)
        )
    }

    override fun encodeTransfer(payload: TransferPayload, proofBytes: ByteArray): EvmCall {
        requireJoinSplitShape(payload)
        val tuple = transferTuple(payload, proofBytes)
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.TRANSFER_SIGNATURE, tuple)
        )
    }

    override fun encodeTransferWithAuthorization(
        payload: TransferPayload,
        proofBytes: ByteArray,
        authorization: EvmPrivacyActionAuthorization
    ): EvmCall {
        requireJoinSplitShape(payload)
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.TRANSFER_WITH_AUTHORIZATION_SIGNATURE,
                listOf(transferTuple(payload, proofBytes), authorizationTuple(authorization))
            )
        )
    }

    override fun encodeWithdraw(payload: WithdrawPayload, proofBytes: ByteArray): EvmCall {
        val tuple = withdrawTuple(
            proofBytes = proofBytes,
            root = payload.root.toByteArray(),
            nullifier = payload.input.nullifier.toByteArray(),
            amount = formatCoin(payload.input.amount.value, payload.assetDenom),
            recipientBytes = ClairveilEvmAddressCodec.withdrawRecipientBytes(payload),
            chainId = payload.chainId,
            expiresAtUnix = payload.expiresAtUnix
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.WITHDRAW_SIGNATURE, tuple)
        )
    }

    override fun encodeWithdrawWithAuthorization(
        payload: WithdrawPayload,
        proofBytes: ByteArray,
        authorization: EvmPrivacyActionAuthorization
    ): EvmCall {
        val tuple = withdrawTuple(
            proofBytes = proofBytes,
            root = payload.root.toByteArray(),
            nullifier = payload.input.nullifier.toByteArray(),
            amount = formatCoin(payload.input.amount.value, payload.assetDenom),
            recipientBytes = ClairveilEvmAddressCodec.withdrawRecipientBytes(payload),
            chainId = payload.chainId,
            expiresAtUnix = payload.expiresAtUnix
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.WITHDRAW_WITH_AUTHORIZATION_SIGNATURE,
                listOf(tuple, authorizationTuple(authorization))
            )
        )
    }

    override fun encodePreparedWithdraw(payload: PreparedWithdrawPayload): EvmCall {
        val tuple = withdrawTuple(
            proofBytes = payload.proofBytes(),
            root = payload.root().toByteArray(),
            nullifier = payload.nullifier().toByteArray(),
            amount = payload.amount,
            recipientBytes = ClairveilEvmAddressCodec.withdrawRecipientBytes(payload),
            chainId = payload.chainId,
            expiresAtUnix = payload.expiresAtUnix
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.WITHDRAW_SIGNATURE, tuple)
        )
    }

    override fun encodePreparedWithdrawWithAuthorization(
        payload: PreparedWithdrawPayload,
        authorization: EvmPrivacyActionAuthorization
    ): EvmCall {
        val tuple = withdrawTuple(
            proofBytes = payload.proofBytes(),
            root = payload.root().toByteArray(),
            nullifier = payload.nullifier().toByteArray(),
            amount = payload.amount,
            recipientBytes = ClairveilEvmAddressCodec.withdrawRecipientBytes(payload),
            chainId = payload.chainId,
            expiresAtUnix = payload.expiresAtUnix
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.WITHDRAW_WITH_AUTHORIZATION_SIGNATURE,
                listOf(tuple, authorizationTuple(authorization))
            )
        )
    }

    override fun encodeBatchTransfer(payload: PreparedBatchTransferPayload, proof: PreparedBatchTransferProof): EvmCall {
        if (proof.requestPayloadHash != payload.payloadHash) {
            throw ClairveilException(
                ClairveilErrorCode.PROVER_PAYLOAD_HASH_MISMATCH,
                "Batch transfer proof payload hash does not match request"
            )
        }
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.SINGLE_PROOF_BATCH_TRANSFER_SIGNATURE,
                singleProofBatchTransferTuple(payload, proof)
            )
        )
    }

    override fun encodeBatchTransferWithAuthorization(
        payload: PreparedBatchTransferPayload,
        proof: PreparedBatchTransferProof,
        authorization: EvmPrivacyActionAuthorization
    ): EvmCall {
        if (proof.requestPayloadHash != payload.payloadHash) {
            throw ClairveilException(
                ClairveilErrorCode.PROVER_PAYLOAD_HASH_MISMATCH,
                "Batch transfer proof payload hash does not match request"
            )
        }
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.SINGLE_PROOF_BATCH_TRANSFER_WITH_AUTHORIZATION_SIGNATURE,
                listOf(singleProofBatchTransferTuple(payload, proof), authorizationTuple(authorization))
            )
        )
    }

    override fun encodeDirectBatchTransfer(
        batchId: Bytes32,
        requests: List<EvmBatchTransferRequest>
    ): EvmCall {
        requireDirectBatchRequests(requests)
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.BATCH_TRANSFER_SIGNATURE,
                listOf(
                    EvmAbi.Value.Bytes32Value(batchId.toByteArray()),
                    EvmAbi.Value.TupleArray(
                        requests.map { request ->
                            requireJoinSplitShape(request.payload)
                            transferTuple(request.payload, request.proofBytes)
                        }
                    )
                )
            )
        )
    }

    override fun encodeDirectBatchTransferWithAuthorization(
        batchId: Bytes32,
        requests: List<EvmAuthorizedBatchTransferRequest>
    ): EvmCall {
        if (requests.isEmpty()) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Authorized direct batch transfer must not be empty")
        }
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(
                ClairveilEvmPrecompileAbi.BATCH_TRANSFER_WITH_AUTHORIZATION_SIGNATURE,
                listOf(
                    EvmAbi.Value.Bytes32Value(batchId.toByteArray()),
                    EvmAbi.Value.TupleArray(
                        requests.map { item ->
                            requireJoinSplitShape(item.request.payload)
                            EvmAbi.Value.Tuple(
                                listOf(
                                    transferTuple(item.request.payload, item.request.proofBytes),
                                    authorizationTuple(item.authorization)
                                )
                            )
                        }
                    )
                )
            )
        )
    }

    private fun singleProofBatchTransferTuple(
        payload: PreparedBatchTransferPayload,
        proof: PreparedBatchTransferProof
    ): EvmAbi.Value.Tuple =
        EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.BytesValue(proof.proofBytes),
                EvmAbi.Value.BytesValue(payload.root.toByteArray()),
                EvmAbi.Value.BytesArray(payload.inputs.map { it.nullifier.toByteArray() }),
                EvmAbi.Value.TupleArray(
                    payload.messageOutputs.map { output ->
                        EvmAbi.Value.Tuple(
                            listOf(
                                EvmAbi.Value.BytesValue(output.commitment.toByteArray()),
                                EvmAbi.Value.BytesValue(output.cipherText),
                                EvmAbi.Value.BytesValue(output.viewTag),
                                EvmAbi.Value.UintValue(output.userPrivacyPolicy.toLong(), bits = 32),
                                EvmAbi.Value.UintValue(output.userDisclosureMode.toLong(), bits = 8),
                                EvmAbi.Value.BytesValue(output.userDisclosureDigest),
                                EvmAbi.Value.BytesValue(output.userDisclosureTargetPubKey),
                                EvmAbi.Value.BytesValue(output.userDisclosurePayload),
                                EvmAbi.Value.BytesValue(output.fullDisclosureDigest),
                                EvmAbi.Value.BytesValue(output.auditDisclosurePayload),
                                EvmAbi.Value.BytesValue(output.selfViewDisclosurePayload)
                            )
                        )
                    }
                ),
                EvmAbi.Value.StringValue(payload.auditKeyId),
                EvmAbi.Value.UintValue(payload.auditKeyEpoch, bits = 64),
                EvmAbi.Value.BytesValue(payload.auditDisclosureTargetPubKey),
                EvmAbi.Value.UintValue(payload.expiresAtUnix, bits = 64)
            )
        )

    private fun transferTuple(payload: TransferPayload, proofBytes: ByteArray): EvmAbi.Value.Tuple =
        EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.BytesValue(proofBytes),
                EvmAbi.Value.BytesValue(payload.root.toByteArray()),
                EvmAbi.Value.BytesArray(payload.inputs.map { it.nullifier.toByteArray() }),
                EvmAbi.Value.BytesArray(payload.outputs.map { it.commitment.toByteArray() }),
                EvmAbi.Value.BytesArray(payload.outputs.map { it.encryptedNote.toByteArray() }),
                EvmAbi.Value.BytesArray(payload.viewTags),
                EvmAbi.Value.UintValue(payload.userPrivacyPolicy.toLong(), bits = 32),
                EvmAbi.Value.BytesValue(payload.preparedUserDisclosure.digest.bytesOrEmpty()),
                EvmAbi.Value.UintValue(payload.userDisclosureMode.toLong(), bits = 8),
                EvmAbi.Value.BytesValue(payload.preparedUserDisclosure.targetPubKey),
                EvmAbi.Value.BytesValue(payload.preparedUserDisclosure.payload),
                EvmAbi.Value.BytesValue(payload.preparedAuditDisclosure.digest.bytesOrEmpty()),
                EvmAbi.Value.BytesValue(payload.preparedAuditDisclosure.targetPubKey),
                EvmAbi.Value.BytesValue(payload.preparedAuditDisclosure.payload),
                EvmAbi.Value.BytesValue(payload.preparedSelfViewDisclosure.digest.bytesOrEmpty()),
                EvmAbi.Value.BytesValue(payload.preparedSelfViewDisclosure.payload),
                EvmAbi.Value.UintValue(payload.expiresAtUnix, bits = 64)
            )
        )

    private fun withdrawTuple(
        proofBytes: ByteArray,
        root: ByteArray,
        nullifier: ByteArray,
        amount: String,
        recipientBytes: ByteArray,
        chainId: String,
        expiresAtUnix: Long
    ): EvmAbi.Value.Tuple =
        EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.BytesValue(proofBytes),
                EvmAbi.Value.BytesValue(root),
                EvmAbi.Value.BytesValue(nullifier),
                EvmAbi.Value.StringValue(amount),
                EvmAbi.Value.AddressValue(recipientBytes),
                EvmAbi.Value.StringValue(chainId),
                EvmAbi.Value.UintValue(expiresAtUnix, bits = 64)
            )
        )

    private fun authorizationTuple(authorization: EvmPrivacyActionAuthorization): EvmAbi.Value.Tuple =
        EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.AddressValue(authorization.effectiveSenderBytes()),
                EvmAbi.Value.AddressValue(authorization.executorBytes()),
                EvmAbi.Value.UintValue(authorization.nonce, bits = 256),
                EvmAbi.Value.UintValue(authorization.deadline, bits = 64),
                EvmAbi.Value.UintValue(authorization.authorizationKind.toLong(), bits = 8),
                EvmAbi.Value.BytesValue(authorization.signature)
            )
        )

    @Deprecated("Legacy ABI support is kept only for historical transaction decoding.")
    internal fun encodeLegacyDepositForTesting(request: DepositSubmitRequest): EvmCall {
        val tuple = EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.StringValue(formatCoin(request.amount.value, request.assetId.value)),
                EvmAbi.Value.BytesValue(request.commitment.toByteArray()),
                EvmAbi.Value.BytesValue(request.encryptedNote.toByteArray())
            )
        )
        return EvmCall(
            to = precompileAddress,
            valueWei = "0",
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.LEGACY_DEPOSIT_SIGNATURE, tuple)
        )
    }

    @Deprecated("Legacy ABI support is kept only for historical transaction decoding.")
    internal fun encodeLegacyWithdrawForTesting(payload: WithdrawPayload, proofBytes: ByteArray): EvmCall {
        val tuple = EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.BytesValue(proofBytes),
                EvmAbi.Value.BytesValue(payload.root.toByteArray()),
                EvmAbi.Value.BytesValue(payload.input.nullifier.toByteArray()),
                EvmAbi.Value.BytesValue(payload.protocolNewNoteCommitment()),
                EvmAbi.Value.BytesValue(payload.protocolEncryptedNote()),
                EvmAbi.Value.StringValue(formatCoin(payload.input.amount.value, payload.assetDenom)),
                EvmAbi.Value.AddressValue(ClairveilEvmAddressCodec.withdrawRecipientBytes(payload)),
                EvmAbi.Value.StringValue(payload.chainId),
                EvmAbi.Value.UintValue(payload.expiresAtUnix, bits = 64)
            )
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.LEGACY_WITHDRAW_SIGNATURE, tuple)
        )
    }

    private fun Bytes32?.bytesOrEmpty(): ByteArray = this?.toByteArray() ?: ByteArray(0)

    private fun formatCoin(amount: BigInteger, denom: String): String {
        if (denom.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.INVALID_AMOUNT, "Privacy denom must not be blank")
        }
        return amount.toString() + denom
    }

    private fun requireJoinSplitShape(payload: TransferPayload) {
        if (payload.inputs.size != CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Clairveil EVM privacy transfer ABI requires exactly $CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS nullifiers, got ${payload.inputs.size}"
            )
        }
        if (payload.outputs.size != CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Clairveil EVM privacy transfer ABI requires exactly $CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS commitments/ciphertexts, got ${payload.outputs.size}"
            )
        }
        if (payload.viewTags.size != CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Clairveil EVM privacy transfer ABI requires exactly $CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS view tags, got ${payload.viewTags.size}"
            )
        }
    }

    private fun requireDirectBatchRequests(requests: List<EvmBatchTransferRequest>) {
        if (requests.isEmpty()) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Direct batch transfer must not be empty")
        }
    }

    private companion object {
        private const val CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS = 2
    }
}
