package io.clairveil.cosmos.transaction.v2

import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.transaction.TxResult
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.query.ClairveilCosmosApi
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.cosmos.transaction.CosmosTxEncoder
import io.clairveil.cosmos.transaction.CosmosUnsignedTx
import io.clairveil.cosmos.transaction.ProtobufCosmosTxEncoder
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.operation.v2.V2BoundarySubmitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** Explicit V2-only writer. Fee/gas policy and transaction keys remain host-owned. No write retry. */
public class CosmosV2Submitter(
    private val config: ClairveilCosmosConfig,
    private val api: ClairveilCosmosApi,
    private val signer: CosmosClairveilSigner,
    snapshots: AuditProofSnapshotSource,
    private val encoder: CosmosTxEncoder = ProtobufCosmosTxEncoder(),
    private val memo: String = "",
    nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
) : ClairveilV2Submitter {
    private val messages = CosmosV2MessageBuilder(config)
    private val boundaries = V2BoundarySubmitter(snapshots, api, config.chainId, nowUnix, ::sign)

    public suspend fun submit(verified: VerifiedAuditProof): TxResult = submit(verified, PrivacySubmissionObserver.untracked)

    override suspend fun submit(verified: VerifiedAuditProof, observer: PrivacySubmissionObserver): TxResult =
        boundaries.submit(verified, observer)

    internal fun walletSubmitter(): ClairveilV2Submitter = boundaries

    private suspend fun sign(verified: VerifiedAuditProof): V2BoundarySubmitter.SignedTransaction {
        val address = signer.address(config.accountPrefix)
        val message = messages.build(verified, address)
        val account = withContext(Dispatchers.IO) { api.getAccountInfo(address) }
        require(account.address == address && account.accountNumber >= 0 && account.sequence >= 0) { "Cosmos account query returned a different signer" }
        val publicKey = signer.publicKey()
        require(publicKey.size == 33 && publicKey[0] in byteArrayOf(2, 3)) { "SIGN_MODE_DIRECT requires a compressed secp256k1 public key" }
        val unsigned = CosmosUnsignedTx(address, account, listOf(message), config.feeAmount, config.gasLimit, memo)
        val request = encoder.buildSignRequest(unsigned, publicKey.copyOf(), config.chainId)
        currentCoroutineContext().ensureActive()
        val signature = signer.signDirect(request.signDocBytes.copyOf())
        require(signature.size == 64) { "SIGN_MODE_DIRECT requires a 64-byte signature" }
        val signed = encoder.buildSignedTx(request, signature.copyOf()).txRawBytes.copyOf()
        val expectedHash = Hex.encode(MessageDigest.getInstance("SHA-256").digest(signed)).uppercase()
        return V2BoundarySubmitter.SignedTransaction(
            signed,
            expectedHash,
            verifySigner = { require(signer.address(config.accountPrefix) == address) { "Cosmos signer changed during approval" } }
        ) { bytes, accepted ->
            val result = withContext(Dispatchers.IO) { api.broadcastTx(bytes, accepted) }
            if (result.code != 0) {
                throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Cosmos V2 transaction rejected with code ${result.code}")
            }
            require(result.txHash.equals(expectedHash, ignoreCase = true)) { "Cosmos result does not match the signed transaction" }
            TxResult(expectedHash, result.height, result.rawLog)
        }
    }
}
