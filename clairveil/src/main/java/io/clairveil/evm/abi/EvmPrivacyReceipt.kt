package io.clairveil.evm.abi

import io.clairveil.core.transaction.MinedRevertEvidence
import java.math.BigInteger

/** Mined evidence only. An RPC timeout or absent receipt must never produce REVERTED. */
public class EvmPrivacyReceipt internal constructor(
    public val hash: String,
    public val height: Long,
    public val status: Status,
    public val feeWei: BigInteger?,
    /** Null for a relay: a single reverted attempt does not revoke an exported proof. */
    public val directRevert: MinedRevertEvidence?
) {
    public enum class Status { CONFIRMED, REVERTED, INCLUDED_UNVERIFIED }
}
