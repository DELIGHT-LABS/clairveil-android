package io.clairveil.evm.transaction.v2

import io.clairveil.core.transaction.TxResult
import io.clairveil.evm.rpc.EvmCall
import io.clairveil.prover.v2.VerifiedAuditProof

/** Operator-reviewed V2 deployment ABI. Never substitute the removed V1 precompile codec. */
public interface EvmV2AbiAdapter {
    public val abiId: String
    public fun encode(verified: VerifiedAuditProof, sender: String): EvmCall
    public fun validateSimulation(response: ByteArray)

    /** Require successful receipt and deployment-specific proof/effect event bindings. */
    public fun validateReceipt(verified: VerifiedAuditProof, sender: String, call: EvmCall, result: TxResult)
}
