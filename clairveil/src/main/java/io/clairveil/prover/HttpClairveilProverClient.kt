package io.clairveil.prover

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException

public class HttpClairveilProverClient(
    baseUrl: String,
    private val authTokenProvider: (() -> String?)? = null,
    private val timeoutMillis: Long = 30_000,
    private val runtimeStatusTimeoutMillis: Long = 10_000,
    private val transport: ProverHttpTransport = JavaNetProverHttpTransport()
) : ClairveilProverClient {
    private val endpoint = baseUrl.trimEnd('/')

    override suspend fun health(): ClairveilProverRuntimeStatus =
        getRuntimeStatus(path = "/healthz", acceptedStatusCodes = setOf(200))

    override suspend fun readiness(): ClairveilProverRuntimeStatus =
        getRuntimeStatus(path = "/readyz", acceptedStatusCodes = setOf(200, 503))

    override suspend fun proveDeposit(request: DepositProverRequest): DepositProof {
        val body = ProverJson.encodeDepositRequest(request)
        val response = transport.postJson(
            url = "$endpoint/v1/prover/deposit",
            body = body,
            headers = authHeaders(),
            timeoutMillis = timeoutMillis
        )
        return ProverJson.decodeDepositProof(response).also { proof ->
            validateDepositCommitment(expected = request.commitment, actual = proof.noteCommitment)
        }
    }

    override suspend fun proveTransfer(request: TransferProverRequest): TransferProof {
        val body = ProverJson.encodeTransferRequest(request)
        val response = transport.postJson(
            url = "$endpoint/v1/prover/transfer",
            body = body,
            headers = authHeaders(),
            timeoutMillis = timeoutMillis
        )
        return ProverJson.decodeTransferProof(response).also { proof ->
            validateHash(expected = request.payloadHash, actual = proof.payloadHash)
        }
    }

    override suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof {
        val body = ProverJson.encodeWithdrawRequest(request)
        val response = transport.postJson(
            url = "$endpoint/v1/prover/withdraw",
            body = body,
            headers = authHeaders(),
            timeoutMillis = timeoutMillis
        )
        return ProverJson.decodeWithdrawProof(response).also { proof ->
            validateHash(expected = request.payloadHash, actual = proof.payloadHash)
        }
    }

    override suspend fun proveBatchTransfer(request: BatchTransferProverRequest): io.clairveil.core.PreparedBatchTransferProof {
        val body = ProverJson.encodeBatchTransferRequest(request)
        val response = transport.postJson(
            url = "$endpoint/v1/proofs/batch-transfer",
            body = body,
            headers = authHeaders(),
            timeoutMillis = timeoutMillis
        )
        return ProverJson.decodeBatchTransferProof(response).also { proof ->
            if (proof.requestPayloadHash != request.payload.payloadHash) {
                throw ClairveilException(
                    ClairveilErrorCode.PROVER_PAYLOAD_HASH_MISMATCH,
                    "Batch transfer prover response payload hash does not match request"
                )
            }
        }
    }

    private fun authHeaders(): Map<String, String> {
        val token = authTokenProvider?.invoke()?.takeIf { it.isNotBlank() } ?: return emptyMap()
        if (token.contains('\r') || token.contains('\n')) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Prover bearer token contains invalid characters"
            )
        }
        return mapOf("Authorization" to "Bearer $token")
    }

    private suspend fun getRuntimeStatus(
        path: String,
        acceptedStatusCodes: Set<Int>
    ): ClairveilProverRuntimeStatus = ProverJson.decodeRuntimeStatus(
        transport.getJson(
            url = "$endpoint$path",
            headers = authHeaders(),
            timeoutMillis = runtimeStatusTimeoutMillis,
            acceptedStatusCodes = acceptedStatusCodes
        )
    )

    private fun validateHash(expected: Bytes32, actual: Bytes32) {
        if (expected != actual) {
            throw ClairveilException(
                ClairveilErrorCode.PROVER_PAYLOAD_HASH_MISMATCH,
                "Prover response payload hash does not match request"
            )
        }
    }

    private fun validateDepositCommitment(expected: Bytes32, actual: Bytes32) {
        if (expected != actual) {
            throw ClairveilException(
                ClairveilErrorCode.PROVER_PAYLOAD_HASH_MISMATCH,
                "Deposit prover response commitment does not match request"
            )
        }
    }
}
