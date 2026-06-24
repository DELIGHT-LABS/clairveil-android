package io.clairveil.prover

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload

public interface ClairveilProverClient {
    public suspend fun proveTransfer(request: TransferProverRequest): TransferProof
    public suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof
}

public data class TransferProverRequest(
    public val requestVersion: String = ClairveilProtocol.PROVER_REQUEST_VERSION,
    public val payload: TransferPayload,
    public val payloadHash: Bytes32 = payload.payloadHash()
) {
    init {
        require(requestVersion == ClairveilProtocol.PROVER_REQUEST_VERSION) {
            "Unsupported prover request version $requestVersion"
        }
    }
}

public data class WithdrawProverRequest(
    public val requestVersion: String = ClairveilProtocol.PROVER_REQUEST_VERSION,
    public val payload: WithdrawPayload,
    public val payloadHash: Bytes32 = payload.payloadHash()
) {
    init {
        require(requestVersion == ClairveilProtocol.PROVER_REQUEST_VERSION) {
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
        require(responseVersion == ClairveilProtocol.PROVER_RESPONSE_VERSION) {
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
        require(responseVersion == ClairveilProtocol.PROVER_RESPONSE_VERSION) {
            "Unsupported prover response version $responseVersion"
        }
    }
}
