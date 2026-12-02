package io.clairveil.evm.abi

import io.clairveil.core.transaction.TxResult
import io.clairveil.evm.config.EvmPrivacyDeployment
import io.clairveil.evm.transaction.v2.EvmV2AbiAdapter
import io.clairveil.prover.v2.VerifiedAuditProof

/** Optional deployment contract for wallets that reconcile receipts after restart or relay handoff. */
public interface RecoverableEvmV2AbiAdapter : EvmV2AbiAdapter {
    public val deployment: EvmPrivacyDeployment

    /** Capture the proof-bound event before broadcasting; retain it in the wallet's authenticated journal. */
    public fun expectedEvent(verified: VerifiedAuditProof, sender: String): EvmPrivacyEvent

    /** Require that this receipt contains the exact expected event from this deployment and for this sender. */
    public fun validateRecoveredReceipt(expected: EvmPrivacyEvent, sender: String, result: TxResult)

    public fun isWithdrawalCall(input: ByteArray): Boolean
    public fun isWithdrawalEvent(event: EvmPrivacyEvent): Boolean
}
