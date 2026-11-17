package io.clairveil.core.disclosure.v2

import io.clairveil.core.account.ShieldedPublicKey
import io.clairveil.core.amount.Amount128
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32

/** Private user/self-view plaintext. Mandatory audit data uses the separate audit-field cipher. */
public class V2DisclosurePlaintext(
    public val plane: V2DisclosurePlane,
    public val outputIndex: Long,
    public val policy: Long,
    public val commitment: Bytes32,
    public val amount: Amount128,
    public val assetId: Bytes32,
    public val senderSpend: ShieldedPublicKey?,
    public val senderView: ShieldedPublicKey?,
    public val recipientSpend: ShieldedPublicKey?,
    public val recipientView: ShieldedPublicKey?,
    public val blinding: Bytes32
) {
    public val bitmap: Long get() = if (plane == V2DisclosurePlane.FULL) 7 else policy
    init {
        require(outputIndex in 0..0xffff_ffffL) { "Disclosure output index must be uint32" }
        V2Encoding.field(commitment.toByteArray(), true)
        V2Encoding.field(assetId.toByteArray(), true)
        V2Encoding.field(blinding.toByteArray(), true)
        if (plane == V2DisclosurePlane.USER) {
            require(policy in 1..7) { "User disclosure policy must be 1..7" }
        } else {
            require(policy == FULL_MARKER) { "Full disclosure marker mismatch" }
        }
        val hasFrom = (bitmap and 4L) != 0L
        val hasTo = (bitmap and 2L) != 0L
        require((senderSpend != null) == hasFrom && (senderView != null) == hasFrom) { "Sender disclosure sentinel mismatch" }
        require((recipientSpend != null) == hasTo && (recipientView != null) == hasTo) { "Recipient disclosure sentinel mismatch" }
        require((bitmap and 1L) != 0L || amount == Amount128.ZERO) { "Undisclosed amount must be zero" }
        listOfNotNull(senderSpend, senderView, recipientSpend, recipientView).forEach { V2Encoding.point(it) }
    }
    override fun toString(): String = "V2DisclosurePlaintext(<redacted>)"
    public companion object { public const val FULL_MARKER: Long = 0xffff_ffffL }
}
