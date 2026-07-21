package io.clairveil.prover

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException

public class UnsupportedClairveilProverClient : ClairveilProverClient {
    override suspend fun proveDeposit(request: DepositProverRequest): DepositProof {
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "No ClairveilProverClient configured"
        )
    }

    override suspend fun proveTransfer(request: TransferProverRequest): TransferProof {
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "No ClairveilProverClient configured"
        )
    }

    override suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof {
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "No ClairveilProverClient configured"
        )
    }

    override suspend fun proveBatchTransfer(request: BatchTransferProverRequest): io.clairveil.core.PreparedBatchTransferProof {
        throw ClairveilException(
            ClairveilErrorCode.UNSUPPORTED_OPERATION,
            "No ClairveilProverClient configured"
        )
    }
}
