package io.clairveil.core

public data class SpendableNote(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val merklePath: MerklePath,
    public val nullifier: Bytes32? = null
)

public data class TransferRecipient(
    public val address: ShieldedAddress,
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val memo: String? = null
)

public data class TransferPlan(
    public val inputs: List<SpendableNote>,
    public val recipients: List<TransferRecipient>,
    public val change: TransferRecipient?,
    public val action: TransferPlanAction = TransferPlanAction.FINAL_TRANSFER,
    public val selectedInputTotal: BaseUnits = inputs.fold(BaseUnits.ZERO) { acc, input -> acc + input.note.amount }
)

public enum class TransferPlanAction {
    PREPARE_DUMMY,
    SELF_MERGE,
    FINAL_TRANSFER
}

public data class TransferInputSelection(
    public val inputs: List<SpendableNote>,
    public val total: BaseUnits,
    public val isFinal: Boolean,
    public val needsZeroDummy: Boolean
)

public object ClairveilPlanner {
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
        val requested = recipients.fold(BaseUnits.ZERO) { acc, recipient -> acc + recipient.amount }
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
        clairveilRequire(!selection.needsZeroDummy, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer needs an explicit zero-value helper note before a larger single note can be split."
        }
        clairveilRequire(selection.total > BaseUnits.ZERO || recipient.amount.isZero(), ClairveilErrorCode.INVALID_AMOUNT) {
            "Insufficient spendable balance"
        }
        clairveilRequire(selection.inputs.size == maxInputs, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires exactly $maxInputs spendable notes for the current Clairveil join-split circuit."
        }

        return if (selection.isFinal) {
            buildTransferPlan(
                inputs = selection.inputs,
                recipients = listOf(recipient),
                changeAddress = changeAddress,
                action = TransferPlanAction.FINAL_TRANSFER,
                maxOutputs = maxOutputs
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
                maxOutputs = maxOutputs
            )
        }
    }

    public fun selectTransferInputs(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        target: BaseUnits
    ): TransferInputSelection {
        val notes = spendableNotes
            .filter { it.note.assetId == assetId }
            .sortedWith(spendablePlannerComparator)

        var requiresDummyForSingleNote = false
        notes.forEachIndexed { index, note ->
            if (note.note.amount >= target) {
                val zeroNote = notes.firstOrNullIndexed { zeroIndex, candidate ->
                    zeroIndex != index && candidate.note.amount.isZero()
                }
                if (zeroNote != null) {
                    return TransferInputSelection(
                        inputs = listOf(note, zeroNote),
                        total = note.note.amount,
                        isFinal = true,
                        needsZeroDummy = false
                    )
                }
                requiresDummyForSingleNote = true
            }
        }

        var bestSufficientPair: Pair<SpendableNote, SpendableNote>? = null
        var bestSufficientTotal = BaseUnits.ZERO
        for (i in notes.indices) {
            if (notes[i].note.amount.isZero()) continue
            for (j in (i + 1) until notes.size) {
                if (notes[j].note.amount.isZero()) continue
                val total = notes[i].note.amount + notes[j].note.amount
                if (total >= target) {
                    val current = notes[i] to notes[j]
                    if (bestSufficientPair == null || betterSufficientPair(current, total, bestSufficientPair, bestSufficientTotal)) {
                        bestSufficientPair = current
                        bestSufficientTotal = total
                    }
                }
            }
        }
        if (bestSufficientPair != null) {
            return TransferInputSelection(
                inputs = bestSufficientPair.toList(),
                total = bestSufficientTotal,
                isFinal = true,
                needsZeroDummy = false
            )
        }

        var bestMergePair: Pair<SpendableNote, SpendableNote>? = null
        var bestMergeTotal = BaseUnits.ZERO
        for (i in notes.indices) {
            if (notes[i].note.amount.isZero()) continue
            for (j in (i + 1) until notes.size) {
                if (notes[j].note.amount.isZero()) continue
                val total = notes[i].note.amount + notes[j].note.amount
                val current = notes[i] to notes[j]
                if (bestMergePair == null || betterMergePair(current, total, bestMergePair, bestMergeTotal)) {
                    bestMergePair = current
                    bestMergeTotal = total
                }
            }
        }
        if (bestMergePair != null) {
            return TransferInputSelection(
                inputs = bestMergePair.toList(),
                total = bestMergeTotal,
                isFinal = false,
                needsZeroDummy = false
            )
        }

        return TransferInputSelection(
            inputs = emptyList(),
            total = BaseUnits.ZERO,
            isFinal = false,
            needsZeroDummy = requiresDummyForSingleNote
        )
    }

    public fun planWithdraw(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        amount: BaseUnits
    ): SpendableNote {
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
    ): SpendableNote? =
        spendableNotes
            .filter { it.note.assetId == assetId && it.note.amount == amount }
            .minWithOrNull(spendablePlannerComparator)

    public fun needsZeroDummy(
        spendableNotes: List<SpendableNote>,
        assetId: AssetId,
        target: BaseUnits
    ): Boolean = selectTransferInputs(spendableNotes, assetId, target).needsZeroDummy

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
        val total = inputs.fold(BaseUnits.ZERO) { acc, input -> acc + input.note.amount }
        val requested = recipients.fold(BaseUnits.ZERO) { acc, recipient -> acc + recipient.amount }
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

    private fun betterSufficientPair(
        candidate: Pair<SpendableNote, SpendableNote>,
        candidateTotal: BaseUnits,
        best: Pair<SpendableNote, SpendableNote>,
        bestTotal: BaseUnits
    ): Boolean {
        candidateTotal.compareTo(bestTotal).takeIf { it != 0 }?.let { return it < 0 }
        candidate.second.note.amount.compareTo(best.second.note.amount).takeIf { it != 0 }?.let { return it < 0 }
        candidate.first.note.amount.compareTo(best.first.note.amount).takeIf { it != 0 }?.let { return it < 0 }
        spendablePlannerComparator.compare(candidate.first, best.first).takeIf { it != 0 }?.let { return it < 0 }
        return spendablePlannerComparator.compare(candidate.second, best.second) < 0
    }

    private fun betterMergePair(
        candidate: Pair<SpendableNote, SpendableNote>,
        candidateTotal: BaseUnits,
        best: Pair<SpendableNote, SpendableNote>,
        bestTotal: BaseUnits
    ): Boolean {
        candidateTotal.compareTo(bestTotal).takeIf { it != 0 }?.let { return it > 0 }
        candidate.second.note.amount.compareTo(best.second.note.amount).takeIf { it != 0 }?.let { return it > 0 }
        candidate.first.note.amount.compareTo(best.first.note.amount).takeIf { it != 0 }?.let { return it > 0 }
        spendablePlannerComparator.compare(candidate.first, best.first).takeIf { it != 0 }?.let { return it < 0 }
        return spendablePlannerComparator.compare(candidate.second, best.second) < 0
    }

    private fun Pair<SpendableNote, SpendableNote>.toList(): List<SpendableNote> = listOf(first, second)

    private inline fun <T> List<T>.firstOrNullIndexed(predicate: (Int, T) -> Boolean): T? {
        for (index in indices) {
            val value = this[index]
            if (predicate(index, value)) return value
        }
        return null
    }
}
