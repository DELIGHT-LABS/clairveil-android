package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.StoredNote

/** A one-step receiver owns this value; the account wallet never caches it. */
internal class HelperProjection private constructor(selection: Selection) {
    private val primaryInput = requireNotNull(selection.primary.nullifier)
    private var selection: Selection? = selection
    private var issued: ClairveilPreparedTransaction? = null
    private var closed = false

    class Selection(
        val primary: StoredNote,
        private val candidates: suspend () -> List<StoredNote>,
        val recoverCompanions: (suspend () -> List<StoredNote>?)? = null,
        private val bindEvidence: suspend (ClairveilPrivacyReadApi) -> HelperChainEvidence
    ) {
        // Local companions are only hints until the proof boundary verifies and reserves the selected pair.
        suspend fun companionCandidates(): List<StoredNote> = candidates()
        suspend fun evidence(api: ClairveilPrivacyReadApi): HelperChainEvidence = bindEvidence(api)
    }

    @Synchronized fun take(asset: AssetId): Selection {
        val value = checkNotNull(selection) { "Helper projection has already been consumed or closed" }
        require(value.primary.note.assetId == asset) { "Helper belongs to another asset" }
        selection = null
        return value
    }

    @Synchronized
    fun issue(step: ClairveilPreparedTransaction) {
        check(!closed && selection == null && issued == null) { "Helper receiver did not prepare exactly one follow-up" }
        check(primaryInput in step.proof.intent.nullifiers) { "Follow-up does not spend the confirmed helper output" }
        step.holdForHelperReturn()
        issued = step
    }

    @Synchronized
    fun accept(step: ClairveilPreparedTransaction) {
        check(step === issued) { "Return the preparation created by this helper receiver" }
        step.releaseForHelperApproval()
        issued = null
    }

    @Synchronized
    fun close(): ClairveilPreparedTransaction? {
        closed = true
        selection = null
        return issued.also { issued = null }
    }

    companion object {
        fun fromPointEvidence(
            outputs: List<StoredNote>,
            evidence: HelperChainEvidence,
            recoverCompanions: (suspend () -> List<StoredNote>?)?,
            localCompanions: suspend () -> List<StoredNote>
        ): HelperProjection = HelperProjection(Selection(outputs.first(), { outputs + localCompanions() }, recoverCompanions) { evidence })

        fun observe(effects: ClairveilHelperEffects, receipt: TxResult, balance: PrivacyBalanceSnapshot): HelperProjection? {
            val height = requireNotNull(receipt.heightOrBlock)
            require(height > 0 && receipt.txHash.isNotBlank())
            if (balance.asset != effects.asset || balance.stateHeight < height) return null
            val available = balance.availableNotes ?: return null
            val outputs = available.filter { it.commitment in effects.outputs }.associateBy { it.commitment }
            if (effects.outputs.any { id -> outputs[id]?.let { it.source?.height == height && it.note.recipient.encoded == effects.scope.shieldedAddress } != true }) return null
            if (outputs.values.map { it.source?.txHash }.distinct().size != 1) return null
            if (!effects.inputs.all { id -> balance.notes.any { it.nullifier == id && it.state == NoteSpendState.SPENT } }) return null
            val primary = outputs.getValue(effects.outputs.first())
            require(effects.inputs.isNotEmpty() || primary.note.amount.isZero()) { "A deposit helper must create a zero note" }
            val at = balance.runtime
            return HelperProjection(Selection(primary, { available }) { api -> HelperChainEvidence.bind(api, at, height, effects) })
        }
    }
}
