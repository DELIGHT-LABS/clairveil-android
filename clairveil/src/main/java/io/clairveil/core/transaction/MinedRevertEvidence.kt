package io.clairveil.core.transaction

/** A direct transaction that a trusted chain adapter matched to a mined failure, never a timeout or relay response. */
public class MinedRevertEvidence(public val chainId: String, public val txHash: String, public val height: Long) {
    init { require(chainId.isNotBlank() && txHash.isNotBlank() && height > 0) }
}
