package io.clairveil.evm

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload
import io.clairveil.core.protocolEncryptedNote
import io.clairveil.core.protocolNewNoteCommitment
import java.math.BigInteger

public class ClairveilEvmPrecompileAbiAdapter(
    private val precompileAddress: String = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
    private val depositProofAbiEnabled: Boolean = false
) : ClairveilPrivacyAbiAdapter {
    override fun encodeDeposit(request: DepositSubmitRequest): EvmCall {
        if (request.hasProof && !depositProofAbiEnabled) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Deposit proof bytes are present but the configured EVM deposit ABI does not accept proof bytes yet"
            )
        }
        val components = mutableListOf(
            EvmAbi.Value.StringValue(formatCoin(request.amount.value, request.assetId.value)),
            EvmAbi.Value.BytesValue(request.commitment.toByteArray()),
            EvmAbi.Value.BytesValue(request.encryptedNote.toByteArray())
        )
        if (depositProofAbiEnabled) {
            components += EvmAbi.Value.BytesValue(request.proofBytes)
        }
        val tuple = EvmAbi.Value.Tuple(components)
        val signature = if (depositProofAbiEnabled) {
            ClairveilEvmPrecompileAbi.DEPOSIT_SIGNATURE_WITH_PROOF
        } else {
            ClairveilEvmPrecompileAbi.DEPOSIT_SIGNATURE
        }
        return EvmCall(
            to = precompileAddress,
            valueWei = "0",
            data = EvmAbi.functionCall(signature, tuple)
        )
    }

    override fun encodeTransfer(payload: TransferPayload, proofBytes: ByteArray): EvmCall {
        requireJoinSplitShape(payload)
        rejectSelfViewDisclosure(payload)
        val tuple = EvmAbi.Value.Tuple(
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
                EvmAbi.Value.BytesValue(payload.preparedAuditDisclosure.payload)
            )
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.TRANSFER_SIGNATURE, tuple)
        )
    }

    override fun encodeWithdraw(payload: WithdrawPayload, proofBytes: ByteArray): EvmCall {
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
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.WITHDRAW_SIGNATURE, tuple)
        )
    }

    override fun encodePreparedWithdraw(payload: PreparedWithdrawPayload): EvmCall {
        val tuple = EvmAbi.Value.Tuple(
            listOf(
                EvmAbi.Value.BytesValue(payload.proofBytes()),
                EvmAbi.Value.BytesValue(payload.root().toByteArray()),
                EvmAbi.Value.BytesValue(payload.nullifier().toByteArray()),
                EvmAbi.Value.BytesValue(ByteArray(Bytes32.SIZE)),
                EvmAbi.Value.BytesValue(ByteArray(Bytes32.SIZE)),
                EvmAbi.Value.StringValue(payload.amount),
                EvmAbi.Value.AddressValue(ClairveilEvmAddressCodec.withdrawRecipientBytes(payload)),
                EvmAbi.Value.StringValue(payload.chainId),
                EvmAbi.Value.UintValue(payload.expiresAtUnix, bits = 64)
            )
        )
        return EvmCall(
            to = precompileAddress,
            data = EvmAbi.functionCall(ClairveilEvmPrecompileAbi.WITHDRAW_SIGNATURE, tuple)
        )
    }

    private fun Bytes32?.bytesOrEmpty(): ByteArray = this?.toByteArray() ?: ByteArray(0)

    private fun formatCoin(amount: BigInteger, denom: String): String {
        if (denom.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.INVALID_AMOUNT, "Privacy denom must not be blank")
        }
        return amount.toString() + denom
    }

    private fun rejectSelfViewDisclosure(payload: TransferPayload) {
        val selfView = payload.preparedSelfViewDisclosure
        if (selfView.digest != null || selfView.payload.isNotEmpty() || selfView.targetPubKey.isNotEmpty()) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy transfer ABI does not support self-view disclosure fields; build the payload with self-view disclosure disabled for EVM transport."
            )
        }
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

    private companion object {
        private const val CLAIRVEIL_EVM_JOIN_SPLIT_ELEMENTS = 2
    }
}
