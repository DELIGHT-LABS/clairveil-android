package io.clairveil.cosmos.transaction.v2

import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.query.requireVerifiedUnspentAtHeight
import io.clairveil.core.transaction.TxResult
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.query.ClairveilCosmosApi
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.cosmos.transaction.CosmosTxEncoder
import io.clairveil.cosmos.transaction.CosmosUnsignedTx
import io.clairveil.cosmos.transaction.ProtobufCosmosTxEncoder
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.VerifiedAuditProof
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** Explicit V2-only writer. Fee/gas policy and transaction keys remain host-owned. No write retry. */
public class CosmosV2Submitter(
    private val config: ClairveilCosmosConfig,
    private val api: ClairveilCosmosApi,
    private val signer: CosmosClairveilSigner,
    private val snapshots: AuditProofSnapshotSource,
    private val encoder: CosmosTxEncoder = ProtobufCosmosTxEncoder(),
    private val memo: String = "",
    private val nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
) : ClairveilV2Submitter {
    private val messages = CosmosV2MessageBuilder(config)
    private val submissions = Mutex()

    public suspend fun submit(verified: VerifiedAuditProof): TxResult = submit(verified, PrivacySubmissionObserver.untracked)

    override suspend fun submit(verified: VerifiedAuditProof, observer: PrivacySubmissionObserver): TxResult = submissions.withLock {
        validateCurrent(verified)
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
        require(signed.isNotEmpty()) { "Missing signed Cosmos transaction" }

        // Host approval may take minutes. Reject stale effects before recording any external attempt.
        currentCoroutineContext().ensureActive()
        require(signer.address(config.accountPrefix) == address) { "Cosmos signer changed during approval" }
        validateCurrent(verified)
        val expectedHash = Hex.encode(MessageDigest.getInstance("SHA-256").digest(signed)).uppercase()
        observer.beforeBroadcast(signed.copyOf(), expectedHash)
        var accepted = false
        val result = withContext(Dispatchers.IO) {
            api.broadcastTx(signed.copyOf()) { txHash ->
                check(!accepted && txHash.equals(expectedHash, ignoreCase = true)) { "Cosmos acknowledgement does not match the signed transaction" }
                accepted = true
                observer.accepted(expectedHash)
            }
        }
        if (result.code != 0) {
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Cosmos V2 transaction rejected with code ${result.code}")
        }
        require(accepted && result.txHash.equals(expectedHash, ignoreCase = true) && (result.height ?: 0) > 0) {
            "Cosmos V2 transaction requires a matching successful committed result"
        }
        TxResult(expectedHash, result.height, result.rawLog)
    }

    private suspend fun validateCurrent(verified: VerifiedAuditProof) {
        currentCoroutineContext().ensureActive()
        val current = withContext(Dispatchers.IO) { snapshots.load() }
        require(current.runtime.trust.chainId == config.chainId) { "Runtime belongs to another chain" }
        verified.requireFresh(current, nowUnix())
        withContext(Dispatchers.IO) { api.requireVerifiedUnspentAtHeight(verified.intent.nullifiers, current.runtime.stateHeight) }
        currentCoroutineContext().ensureActive()
    }
}
