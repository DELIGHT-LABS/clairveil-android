package io.clairveil.core.planning

import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.note.SpendableNote

public data class TransferPlan(
    public val inputs: List<SpendableNote>,
    public val recipients: List<TransferRecipient>,
    public val change: TransferRecipient?,
    public val action: TransferPlanAction = TransferPlanAction.FINAL_TRANSFER,
    public val selectedInputTotal: BaseUnits = inputs.fold(BaseUnits.ZERO) { acc, input -> acc + input.note.amount }
) {
    init {
        Amount128.sum(inputs.map { it.note.amount })
        Amount128.sum((recipients + listOfNotNull(change)).map { it.amount })
        Amount128.fromBaseUnits(selectedInputTotal)
    }
}
