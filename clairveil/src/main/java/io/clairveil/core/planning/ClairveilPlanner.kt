package io.clairveil.core.planning

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilError
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.note.SpendableNote

public object ClairveilPlanner {
    public fun planTransferPreparationActions(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        amount: BaseUnits,
        maxSteps: Int = Int.MAX_VALUE
    ): List<TransferPlanAction> = previewPreparation(
        inputAmounts = spendableNotes.filter { it.note.assetId == assetId }.map { it.note.amount },
        amount = amount,
        forWithdrawal = false,
        maxSteps = maxSteps
    )

    public fun planWithdrawPreparationActions(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        amount: BaseUnits,
        maxSteps: Int = Int.MAX_VALUE
    ): List<TransferPlanAction> = previewPreparation(
        inputAmounts = spendableNotes.filter { it.note.assetId == assetId }.map { it.note.amount },
        amount = amount,
        forWithdrawal = true,
        maxSteps = maxSteps
    )

    public fun planTransfer(
        spendableNotes: List<SpendableNote>,
        recipients: List<TransferRecipient>,
        changeAddress: ShieldedAddress,
        maxInputs: Int = 2,
        maxOutputs: Int = 2
    ): TransferPlan {
        clairveilRequire(recipients.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer must have at least one recipient"
        }
        clairveilRequire(maxInputs == 2 && maxOutputs == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Current Clairveil transfer planner supports 2 inputs and 2 outputs"
        }
        val assetId = recipients.first().assetId
        clairveilRequire(recipients.all { it.assetId == assetId }, ClairveilErrorCode.INVALID_AMOUNT) {
            "All transfer recipients must use the same asset"
        }
        val requested = Amount128.sum(recipients.map { it.amount }).toBaseUnits()
        val selection = selectTransferInputs(spendableNotes, assetId, requested)
        clairveilRequire(!selection.needsZeroDummy, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer needs an explicit zero-value helper note before a larger single note can be split."
        }
        clairveilRequire(selection.total >= requested, ClairveilErrorCode.INVALID_AMOUNT) {
            "Insufficient spendable balance"
        }
        clairveilRequire(selection.isFinal, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires a shielded self-merge before the requested amount can be sent."
        }
        return buildTransferPlan(
            inputs = selection.inputs,
            recipients = recipients,
            changeAddress = changeAddress,
            action = TransferPlanAction.FINAL_TRANSFER,
            maxOutputs = maxOutputs
        )
    }

    public fun planTransferStep(
        spendableNotes: List<SpendableNote>,
        recipient: TransferRecipient,
        changeAddress: ShieldedAddress,
        maxInputs: Int = 2,
        maxOutputs: Int = 2
    ): TransferPlan {
        clairveilRequire(maxInputs == 2 && maxOutputs == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Current Clairveil transfer planner supports 2 inputs and 2 outputs"
        }
        val selection = selectTransferInputs(
            spendableNotes = spendableNotes,
            assetId = recipient.assetId,
            target = recipient.amount
        )
        return planSelectedStep(selection, recipient, changeAddress)
    }

    internal fun planSelectedStep(selection: TransferInputSelection, recipient: TransferRecipient, changeAddress: ShieldedAddress): TransferPlan {
        clairveilRequire(!selection.needsZeroDummy, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer needs an explicit zero-value helper note before a larger single note can be split."
        }
        clairveilRequire(selection.total > BaseUnits.ZERO || recipient.amount.isZero(), ClairveilErrorCode.INVALID_AMOUNT) {
            "Insufficient spendable balance"
        }
        clairveilRequire(selection.inputs.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires exactly two spendable notes for the current Clairveil join-split circuit."
        }

        return if (selection.isFinal) {
            buildTransferPlan(
                inputs = selection.inputs,
                recipients = listOf(recipient),
                changeAddress = changeAddress,
                action = TransferPlanAction.FINAL_TRANSFER,
                maxOutputs = 2
            )
        } else {
            buildTransferPlan(
                inputs = selection.inputs,
                recipients = listOf(
                    TransferRecipient(
                        address = changeAddress,
                        assetId = recipient.assetId,
                        amount = selection.total,
                        memo = "self-merge"
                    )
                ),
                changeAddress = changeAddress,
                action = TransferPlanAction.SELF_MERGE,
                maxOutputs = 2
            )
        }
    }

    public fun selectTransferInputs(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        target: BaseUnits
    ): TransferInputSelection {
        val notes = spendableNotes.filter { it.note.assetId == assetId }.sortedWith(spendablePlannerComparator)
        val selection = JoinSplitInputs.select(notes.map { it.note.amount }, target)
            ?: return TransferInputSelection(emptyList(), BaseUnits.ZERO, isFinal = false, needsZeroDummy = true)
        val pair = listOf(notes[selection.first], notes[selection.second])
        return TransferInputSelection(pair, pair[0].note.amount + pair[1].note.amount, selection.final, false)
    }

    /** A confirmed helper is an input constraint, not a hint to replan using unrelated notes. */
    internal fun selectWithHelper(required: SpendableNote, candidates: List<SpendableNote>, target: BaseUnits): TransferInputSelection? {
        val partners = candidates.filter {
            it.commitment != required.commitment && it.note.assetId == required.note.assetId &&
                (it.note.amount + required.note.amount).value <= Amount128.MAX_VALUE
        }
        val sufficient = partners.filter { it.note.amount + required.note.amount >= target }.minWithOrNull(spendablePlannerComparator)
        val partner = sufficient ?: partners.filter { !it.note.amount.isZero() && !required.note.amount.isZero() }
            .maxWithOrNull(spendablePlannerComparator) ?: return null
        val pair = listOf(required, partner).sortedWith(compareBy<SpendableNote> { it.note.amount.isZero() }.then(spendablePlannerComparator))
        return TransferInputSelection(pair, required.note.amount + partner.note.amount, isFinal = sufficient != null, needsZeroDummy = false)
    }

    public fun planWithdraw(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        amount: BaseUnits
    ): SpendableNote {
        Amount128.fromBaseUnits(amount).requirePositive()
        return spendableNotes.firstOrNull { it.note.assetId == assetId && it.note.amount == amount }
            ?: clairveilError(
                ClairveilErrorCode.INVALID_AMOUNT,
                "Withdraw requires an exact-match note. Create the desired note size with a shielded self-transfer first."
            )
    }

    public fun findExactWithdrawNote(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        amount: BaseUnits
    ): SpendableNote? {
        Amount128.fromBaseUnits(amount).requirePositive()
        return spendableNotes
            .filter { it.note.assetId == assetId && it.note.amount == amount }
            .minWithOrNull(spendablePlannerComparator)
    }

    public fun needsZeroDummy(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        target: BaseUnits
    ): Boolean = selectTransferInputs(spendableNotes, assetId, target).needsZeroDummy

    /** Preview only, from the available inventory. An explicit [maxSteps] also counts the final input selection. */
    public fun previewPreparation(
        inputAmounts: List<BaseUnits>,
        amount: BaseUnits,
        forWithdrawal: Boolean,
        maxSteps: Int = Int.MAX_VALUE
    ): List<TransferPlanAction> {
        val requested = Amount128.fromBaseUnits(amount)
        if (forWithdrawal) requested.requirePositive()
        clairveilRequire(maxSteps > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Privacy preparation maxSteps must be positive"
        }
        clairveilRequire(inputAmounts.all { it.value <= Amount128.MAX_VALUE }, ClairveilErrorCode.INVALID_AMOUNT) {
            "Note amount is outside uint128 range"
        }
        if (forWithdrawal && amount in inputAmounts) return emptyList()

        val amounts = inputAmounts.sorted()
        val first = JoinSplitInputs.select(amounts, amount)
        val actions = mutableListOf<TransferPlanAction>()
        fun intermediate(action: TransferPlanAction) {
            clairveilRequire(actions.size < maxSteps - 1, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Privacy preparation planner exceeded $maxSteps steps"
            }
            actions += action
        }

        if (first == null) {
            intermediate(TransferPlanAction.PREPARE_DUMMY)
        } else if (!first.final) {
            intermediate(TransferPlanAction.SELF_MERGE)
            var required = amounts[first.first] + amounts[first.second]
            // Like selectWithHelper: finish with a legal partner, otherwise merge the largest legal one.
            // Each merge consumes a positive note. A partner that overflows cannot fit a later, larger output.
            for (i in amounts.indices.reversed()) {
                if (i == first.first || i == first.second) continue
                val partner = amounts[i]
                if (partner.isZero()) break
                val total = required + partner
                if (total.value > Amount128.MAX_VALUE) continue
                required = total
                if (required >= amount) break
                intermediate(TransferPlanAction.SELF_MERGE)
            }
            clairveilRequire(required >= amount, ClairveilErrorCode.INVALID_AMOUNT) {
                "No eligible partner for the required merge output within the uint128 proof limit"
            }
        }
        if (forWithdrawal) actions += TransferPlanAction.FINAL_TRANSFER
        return actions
    }

    private fun buildTransferPlan(
        inputs: List<SpendableNote>,
        recipients: List<TransferRecipient>,
        changeAddress: ShieldedAddress,
        action: TransferPlanAction,
        maxOutputs: Int
    ): TransferPlan {
        clairveilRequire(inputs.size == 2, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires exactly two inputs for the current Clairveil join-split circuit."
        }
        val total = Amount128.sum(inputs.map { it.note.amount }).toBaseUnits()
        val requested = Amount128.sum(recipients.map { it.amount }).toBaseUnits()
        clairveilRequire(total >= requested, ClairveilErrorCode.INVALID_AMOUNT) {
            "Transfer outputs exceed selected inputs"
        }
        val assetId = recipients.first().assetId
        val changeAmount = total - requested
        val change = if (changeAmount.isZero()) {
            null
        } else {
            TransferRecipient(
                address = changeAddress,
                assetId = assetId,
                amount = changeAmount,
                memo = "change"
            )
        }
        val outputCount = recipients.size + if (change != null) 1 else 0
        clairveilRequire(outputCount <= maxOutputs, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires more than $maxOutputs outputs"
        }
        return TransferPlan(
            inputs = inputs,
            recipients = recipients,
            change = change,
            action = action,
            selectedInputTotal = total
        )
    }

    private val spendablePlannerComparator: Comparator<SpendableNote> =
        compareBy<SpendableNote> { it.note.amount.value }
            .thenBy { it.note.source?.height ?: Long.MAX_VALUE }
            .thenBy { it.note.source?.txHash.orEmpty().lowercase() }
            .thenBy { it.nullifier?.toHex().orEmpty() }
            .thenBy { it.commitment.toHex() }
}
