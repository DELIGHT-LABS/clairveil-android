package io.clairveil.sample.maroo

import io.clairveil.cosmos.transaction.CosmosTxResult
import io.clairveil.evm.ClairveilEvmClient
import io.clairveil.evm.rpc.EvmCall
import io.clairveil.evm.rpc.JavaNetEvmRpcClient
import io.clairveil.evm.signing.ClairveilEvmLegacyRawTransactionSigner
import io.clairveil.evm.signing.ClairveilEvmLegacyTransaction
import io.clairveil.evm.signing.EvmSigner
import io.clairveil.evm.transaction.v2.EvmV2Submitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.sample.wallet.DevelopmentAccount
import io.clairveil.sample.wallet.SampleProfile
import java.math.BigInteger

internal class MarooLocalWallet(val profile: SampleProfile, private val queries: ClairveilPrivacyReadApi) {
    val abi = MarooDeployments.local
    val rpc = JavaNetEvmRpcClient("http://127.0.0.1:8545")
    private val maxFee = profile.config.feeAmount.removeSuffix(profile.config.denom).toBigInteger()

    private fun signer(account: DevelopmentAccount) = object : EvmSigner {
        override suspend fun chainId() = abi.deployment.evmChainId
        override suspend fun address() = account.address
        override suspend fun signTransaction(call: EvmCall): ByteArray {
            require(rpc.getChainId() == chainId() && call.to.equals(abi.deployment.address, true))
            val estimate = rpc.estimateGas(address(), call)
            val limit = profile.config.gasLimit.toBigInteger()
            require(estimate.signum() > 0 && estimate <= limit) { "Estimated gas exceeds the local block limit" }
            val gas = minOf(limit, estimate + (estimate + BigInteger.valueOf(4)) / BigInteger.valueOf(5))
            // Use the local Maroo validator gas price floor when the fee oracle quotes less.
            val price = rpc.gasPrice().max(BigInteger.valueOf(8_000_000_000_000L))
            val fee = gas * price
            require(fee <= maxFee) { "Estimated EVM fee exceeds the local profile limit" }
            val value = call.valueWei.toBigInteger()
            require(rpc.getBalanceWei(address()) >= value + fee) { "Insufficient test funds for gas and value" }
            val tx = ClairveilEvmLegacyTransaction(chainId(), rpc.pendingNonce(address()), price, gas, call.to, value, call.data)
            return ClairveilEvmLegacyRawTransactionSigner.sign(tx, account.signer::signEvmHash)
        }
    }

    fun client(account: DevelopmentAccount) = ClairveilEvmClient(abi.deployment, rpc, signer(account), abi, queries)
    fun relay(account: DevelopmentAccount, snapshots: AuditProofSnapshotSource) =
        EvmV2Submitter(abi.deployment, rpc, signer(account), abi, queries, snapshots)

    suspend fun receipt(hash: String): CosmosTxResult {
        val receipt = requireNotNull(rpc.minedReceipt("0x" + hash.removePrefix("0x"))) { "Receipt pending" }
        return CosmosTxResult(
            hash,
            receipt.getString("blockNumber").removePrefix("0x").toLong(16),
            if (receipt.getString("status") == "0x1") 0 else 1
        )
    }
}
