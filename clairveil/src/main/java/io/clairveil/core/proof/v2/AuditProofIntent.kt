package io.clairveil.core.proof.v2

import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.transaction.v2.V2OutputEffects
import io.clairveil.core.types.Bytes32

/** Public proof-bound effects. Principal is canonical creator/recipient bytes, never the gas payer. */
public class AuditProofIntent(
    public val kind: AuditKind,
    public val expiresAtUnix: Long,
    public val merkleRoot: Bytes32? = null,
    nullifiers: List<Bytes32> = emptyList(),
    outputs: List<V2OutputEffect> = emptyList(),
    public val publicAmount: Amount128? = null,
    public val publicAsset: Bytes32? = null,
    principal: ByteArray = ByteArray(0)
) {
    private val inputs = nullifiers.toList()
    private val effects = outputs.toList()
    private val address = principal.copyOf()
    public val nullifiers: List<Bytes32> get() = inputs.toList()
    public val outputs: List<V2OutputEffect> get() = effects.toList()
    public val principal: ByteArray get() = address.copyOf()
    init {
        require(expiresAtUnix > 0)
        kind.validateCounts(inputs.size, effects.size)
        require(inputs.distinct().size == inputs.size)
        inputs.forEach { V2Encoding.field(it.toByteArray(), true) }
        if (inputs.isEmpty()) require(merkleRoot == null) else V2Encoding.field(requireNotNull(merkleRoot).toByteArray(), true)
        V2OutputEffects.encodeAux(kind, effects)
        if (kind == AuditKind.BATCH_TRANSFER) require(effects.map { it.selfViewDisclosurePayload.isNotEmpty() }.distinct().size == 1) { "Batch self-view must be all-or-none" }
        if (kind == AuditKind.DEPOSIT || kind == AuditKind.WITHDRAW) {
            require(publicAmount != null && publicAsset != null && address.isNotEmpty())
            V2Encoding.field(publicAsset.toByteArray(), true)
            if (kind == AuditKind.WITHDRAW) require(publicAmount.toBaseUnits().value.signum() > 0)
        } else {
            require(publicAmount == null && publicAsset == null && address.isEmpty())
        }
    }
}
