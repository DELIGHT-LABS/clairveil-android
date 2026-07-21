package io.clairveil.prover

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.EdwardsPoint
import io.clairveil.core.GoClairveilCompat
import io.clairveil.core.PreparedBatchTransferPayload
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload

public interface ClairveilProverClient {
    public suspend fun proveDeposit(request: DepositProverRequest): DepositProof
    public suspend fun proveTransfer(request: TransferProverRequest): TransferProof
    public suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof
    public suspend fun proveBatchTransfer(request: BatchTransferProverRequest): PreparedBatchTransferProof
}

public data class DepositProverRequest(
    public val requestVersion: String = ClairveilProtocol.DEPOSIT_PROVER_REQUEST_VERSION,
    public val commitment: Bytes32,
    public val amount: BaseUnits,
    public val assetId: AssetId,
    public val randomness: Bytes32,
    public val receiverSpendPubKey: ByteArray,
    public val receiverViewPubKey: ByteArray
) {
    init {
        require(requestVersion == ClairveilProtocol.DEPOSIT_PROVER_REQUEST_VERSION) {
            "Unsupported prover request version $requestVersion"
        }
        require(assetId.value.isNotBlank()) { "Deposit prover assetId must not be blank" }
        require(receiverSpendPubKey.size == Bytes32.SIZE) {
            "Deposit prover spend public key must be ${Bytes32.SIZE} bytes"
        }
        require(receiverViewPubKey.size == Bytes32.SIZE) {
            "Deposit prover view public key must be ${Bytes32.SIZE} bytes"
        }
    }

    public companion object {
        public fun fromNote(
            note: ClairveilNote,
            commitment: Bytes32 = Bytes32.from(
                GoClairveilCompat.canonicalBytes(
                    GoClairveilCompat.mimcHash(
                        note.receiverSpendPubKeyX,
                        note.receiverSpendPubKeyY,
                        note.receiverViewPubKeyX,
                        note.receiverViewPubKeyY,
                        note.amount.value,
                        note.assetField,
                        note.randomness
                    )
                )
            )
        ): DepositProverRequest = DepositProverRequest(
            commitment = commitment,
            amount = note.amount,
            assetId = note.assetId,
            randomness = Bytes32.from(GoClairveilCompat.canonicalBytes(note.randomness)),
            receiverSpendPubKey = GoClairveilCompat.encodePoint(
                EdwardsPoint(note.receiverSpendPubKeyX, note.receiverSpendPubKeyY)
            ),
            receiverViewPubKey = GoClairveilCompat.encodePoint(
                EdwardsPoint(note.receiverViewPubKeyX, note.receiverViewPubKeyY)
            )
        )
    }
}

public data class DepositProof(
    public val responseVersion: String,
    public val proofBytes: ByteArray,
    public val publicInputs: List<Bytes32> = emptyList()
) {
    init {
        require(responseVersion == ClairveilProtocol.DEPOSIT_PROVER_RESPONSE_VERSION) {
            "Unsupported prover response version $responseVersion"
        }
    }
}

public data class TransferProverRequest(
    public val requestVersion: String = ClairveilProtocol.TRANSFER_PROVER_REQUEST_VERSION,
    public val payload: TransferPayload,
    public val payloadHash: Bytes32 = payload.payloadHash()
) {
    init {
        require(requestVersion == ClairveilProtocol.TRANSFER_PROVER_REQUEST_VERSION) {
            "Unsupported prover request version $requestVersion"
        }
    }
}

public data class WithdrawProverRequest(
    public val requestVersion: String = ClairveilProtocol.WITHDRAW_PROVER_REQUEST_VERSION,
    public val payload: WithdrawPayload,
    public val payloadHash: Bytes32 = payload.payloadHash()
) {
    init {
        require(requestVersion == ClairveilProtocol.WITHDRAW_PROVER_REQUEST_VERSION) {
            "Unsupported prover request version $requestVersion"
        }
    }
}

public data class TransferProof(
    public val responseVersion: String,
    public val payloadHash: Bytes32,
    public val proofBytes: ByteArray,
    public val publicInputs: List<Bytes32> = emptyList()
) {
    init {
        require(responseVersion == ClairveilProtocol.TRANSFER_PROVER_RESPONSE_VERSION) {
            "Unsupported prover response version $responseVersion"
        }
    }
}

public data class WithdrawProof(
    public val responseVersion: String,
    public val payloadHash: Bytes32,
    public val proofBytes: ByteArray,
    public val publicInputs: List<Bytes32> = emptyList()
) {
    init {
        require(responseVersion == ClairveilProtocol.WITHDRAW_PROVER_RESPONSE_VERSION) {
            "Unsupported prover response version $responseVersion"
        }
    }
}

public data class BatchTransferProverRequest(
    public val requestVersion: String = ClairveilProtocol.BATCH_TRANSFER_PROVER_REQUEST_VERSION,
    public val payload: PreparedBatchTransferPayload
) {
    init {
        require(requestVersion == ClairveilProtocol.BATCH_TRANSFER_PROVER_REQUEST_VERSION) {
            "Unsupported batch transfer prover request version $requestVersion"
        }
    }
}
