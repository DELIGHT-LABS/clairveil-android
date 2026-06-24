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
    public val change: TransferRecipient?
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
        val selected = mutableListOf<SpendableNote>()
        var total = BaseUnits.ZERO
        for (candidate in spendableNotes.filter { it.note.assetId == assetId }.sortedBy { it.note.amount.value }) {
            selected.add(candidate)
            total += candidate.note.amount
            if (selected.size == maxInputs) break
        }
        clairveilRequire(total >= requested, ClairveilErrorCode.INVALID_AMOUNT) {
            "Insufficient spendable balance"
        }
        clairveilRequire(selected.size == maxInputs, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires exactly $maxInputs spendable notes for the current Clairveil join-split circuit. Deposit twice or split notes first."
        }
        clairveilRequire(selected.size <= maxInputs, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Transfer requires more than $maxInputs inputs"
        }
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
            inputs = selected,
            recipients = recipients,
            change = change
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
}
