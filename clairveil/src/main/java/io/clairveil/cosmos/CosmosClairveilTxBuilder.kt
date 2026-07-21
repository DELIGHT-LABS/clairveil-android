package io.clairveil.cosmos

import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.PreparedBatchTransferPayload
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload
import io.clairveil.prover.TransferProof
import io.clairveil.prover.WithdrawProof

public class CosmosClairveilTxBuilder(
    private val config: ClairveilCosmosConfig
) {
    public fun buildDepositMsg(creator: String, request: DepositSubmitRequest): CosmosClairveilMsg.Deposit {
        return CosmosClairveilMsg.Deposit(
            creator = creator,
            amount = request.amount.toCosmosCoin(config.denom),
            noteCommitment = request.commitment,
            encryptedNote = request.encryptedNote,
            proofBytes = request.proofBytes
        )
    }

    public fun buildTransferMsg(
        creator: String,
        payload: TransferPayload,
        proof: TransferProof
    ): CosmosClairveilMsg.Transfer {
        return CosmosClairveilMsg.Transfer(
            creator = creator,
            payload = payload,
            payloadHash = payload.payloadHash(),
            proofBytes = proof.proofBytes
        )
    }

    public fun buildWithdrawMsg(
        creator: String,
        payload: WithdrawPayload,
        proof: WithdrawProof,
        amount: BaseUnits = payload.input.amount
    ): CosmosClairveilMsg.Withdraw {
        return CosmosClairveilMsg.Withdraw(
            creator = creator,
            payload = payload,
            amount = amount.toCosmosCoin(config.denom),
            recipient = payload.transparentRecipient,
            chainId = payload.chainId,
            expiresAtUnix = payload.expiresAtUnix,
            payloadHash = payload.payloadHash(),
            nullifier = payload.input.nullifier,
            proofBytes = proof.proofBytes
        )
    }

    public fun buildBatchTransferMsg(
        creator: String,
        payload: PreparedBatchTransferPayload,
        proof: PreparedBatchTransferProof
    ): CosmosClairveilMsg.BatchTransfer =
        CosmosClairveilMsg.BatchTransfer(
            creator = creator,
            payload = payload,
            proof = proof
        )

    public fun buildPreparedWithdrawMsg(
        creator: String,
        payload: PreparedWithdrawPayload
    ): CosmosClairveilMsg.PreparedWithdraw {
        return CosmosClairveilMsg.PreparedWithdraw(
            creator = creator,
            payload = payload
        )
    }

    public fun buildUnsignedTx(
        signerAddress: String,
        accountInfo: CosmosAccountInfo,
        messages: List<CosmosClairveilMsg>,
        memo: String = ""
    ): CosmosUnsignedTx {
        return CosmosUnsignedTx(
            signerAddress = signerAddress,
            accountInfo = accountInfo,
            messages = messages,
            feeAmount = config.feeAmount,
            gasLimit = config.gasLimit,
            memo = memo
        )
    }
}

public fun CosmosClairveilMsg.Deposit.assertWithdrawFieldsAbsent(): CosmosClairveilMsg.Deposit = this

@Suppress("UNUSED_PARAMETER")
private fun unused(bytes32: Bytes32) = Unit
