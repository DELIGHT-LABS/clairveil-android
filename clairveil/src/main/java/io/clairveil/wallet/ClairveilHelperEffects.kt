package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.types.Bytes32
import io.clairveil.storage.PrivacyNoteScope
import java.util.Collections

/** Private reconciliation metadata. Persist with the authenticated intent before broadcast, in proof output order. Never an authorization. */
public class ClairveilHelperEffects(
    public val scope: PrivacyNoteScope,
    public val asset: AssetId,
    inputs: List<Bytes32>,
    outputs: List<Bytes32>,
    recoveryOutputs: List<ClairveilHelperOutput>
) {
    /** Existing journals contain only the identifiers; use discovery for those records. */
    public constructor(scope: PrivacyNoteScope, asset: AssetId, inputs: List<Bytes32>, outputs: List<Bytes32>) :
        this(scope, asset, inputs, outputs, emptyList())

    public val inputs: List<Bytes32> = Collections.unmodifiableList(ArrayList(inputs))
    public val outputs: List<Bytes32> = Collections.unmodifiableList(ArrayList(outputs))
    public val recoveryOutputs: List<ClairveilHelperOutput> = Collections.unmodifiableList(ArrayList(recoveryOutputs))
    internal val shape: HelperEffectsShape = HelperEffectsShape.fromCounts(this.inputs.size, this.outputs.size)

    init {
        require(this.inputs.distinct().size == this.inputs.size && this.outputs.distinct().size == this.outputs.size) {
            "Duplicate helper identifiers"
        }
        if (this.recoveryOutputs.isNotEmpty()) {
            require(this.recoveryOutputs.map { it.commitment } == this.outputs) { "Helper recovery outputs differ from the signed output order" }
            require(this.recoveryOutputs.all { it.kind == shape.kind }) { "Wrong note envelope for this helper" }
        }
    }

    override fun toString(): String = "ClairveilHelperEffects(<redacted>)"
}
