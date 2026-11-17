package io.clairveil.evm.transaction.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.requireVerifiedUnspentAtHeight
import io.clairveil.core.transaction.TxResult
import io.clairveil.evm.address.ClairveilEvmAddressCodec
import io.clairveil.evm.config.EvmPrivacyDeployment
import io.clairveil.evm.rpc.EvmRpcClient
import io.clairveil.evm.signing.EvmSigner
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
import org.bouncycastle.crypto.digests.KeccakDigest
import org.json.JSONObject

/** Same V2 proof/lifecycle as Cosmos; only ABI, sender-aware simulation and chain signing differ. */
public class EvmV2Submitter(
    private val deployment: EvmPrivacyDeployment,
    private val rpc: EvmRpcClient,
    private val signer: EvmSigner,
    private val abi: EvmV2AbiAdapter,
    private val queries: ClairveilV2ReadQueries,
    private val snapshots: AuditProofSnapshotSource,
    private val nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
) : ClairveilV2Submitter {
    private val submissions = Mutex()
    init { require(abi.abiId == deployment.abi) { "V2 ABI differs from trusted deployment" } }

    override suspend fun submit(verified: VerifiedAuditProof, observer: PrivacySubmissionObserver): TxResult = withContext(Dispatchers.IO) {
        submissions.withLock {
            validateCurrent(verified)
            val sender = signer.address()
            val principal = ClairveilEvmAddressCodec.evmAddressBytes(sender)
            if (verified.intent.kind == AuditKind.DEPOSIT) require(verified.intent.principal.contentEquals(principal)) { "Deposit must be user-paid" }
            val encoded = abi.encode(verified, sender)
            val call = encoded.copy(data = encoded.data.copyOf())
            require(call.to.equals(deployment.address, ignoreCase = true) && call.data.size >= 4)
            val value = call.valueWei.toBigInteger()
            require(value.signum() >= 0 && call.gasLimit?.let { it > 0 } != false)
            if (verified.intent.kind == AuditKind.DEPOSIT) {
                require(verified.intent.publicAsset == deployment.nativeAsset && value == requireNotNull(verified.intent.publicAmount).value)
            } else {
                require(value.signum() == 0)
            }
            abi.validateSimulation(rpc.simulate(sender, call.copy(data = call.data.copyOf())))
            val signed = signer.signTransaction(call.copy(data = call.data.copyOf())).copyOf()
            require(signed.isNotEmpty())
            currentCoroutineContext().ensureActive()
            require(signer.address().equals(sender, ignoreCase = true)) { "Signer changed during approval" }
            validateCurrent(verified)
            val digest = KeccakDigest(256)
            digest.update(signed, 0, signed.size)
            val expectedHash = "0x" + Hex.encode(ByteArray(32).also { digest.doFinal(it, 0) })
            observer.beforeBroadcast(signed.copyOf(), expectedHash)
            var accepted = false
            val result = rpc.sendRawTransaction(signed.copyOf()) { txHash ->
                require(!accepted && txHash.equals(expectedHash, ignoreCase = true))
                accepted = true
                observer.accepted(expectedHash)
            }
            require(accepted && result.txHash.equals(expectedHash, ignoreCase = true) && (result.heightOrBlock ?: 0) > 0)
            val receipt = JSONObject(requireNotNull(result.rawResponse))
            require(receipt.getString("blockNumber").equals("0x" + requireNotNull(result.heightOrBlock).toString(16), true)) { "EVM receipt block mismatch" }
            require(receipt.getString("status").equals("0x1", true) && receipt.getString("transactionHash").equals(expectedHash, true)) { "Missing matching successful EVM receipt" }
            require(receipt.getString("from").equals(sender, true) && receipt.getString("to").equals(deployment.address, true))
            abi.validateReceipt(verified, sender, call, result)
            result
        }
    }

    private suspend fun validateCurrent(verified: VerifiedAuditProof) {
        currentCoroutineContext().ensureActive()
        require(rpc.getChainId() == deployment.evmChainId && signer.chainId() == deployment.evmChainId) { "EVM network/signer mismatch" }
        val current = snapshots.load()
        require(current.runtime.trust.chainId == deployment.privacyChainId)
        verified.requireFresh(current, nowUnix())
        queries.requireVerifiedUnspentAtHeight(verified.intent.nullifiers, current.runtime.stateHeight)
    }
}
