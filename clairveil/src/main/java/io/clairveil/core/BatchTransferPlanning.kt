package io.clairveil.core

public data class BatchTransferPayment(
    public val recipient: ShieldedAddress,
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val disclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate()
)

public data class BatchTransferPlan(
    public val inputs: List<SpendableNote>,
    public val outputs: List<PlannedBatchTransferOutput>,
    public val inputTotal: BaseUnits,
    public val paymentTotal: BaseUnits,
    public val change: BaseUnits,
    public val outputMode: BatchTransferOutputMode
)

public data class PlannedBatchTransferOutput(
    public val kind: BatchTransferOutputKind,
    public val recipient: ShieldedAddress,
    public val assetId: AssetId,
    public val amount: BaseUnits,
    public val disclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate()
)

public object ClairveilBatchPlanner {
    public fun planBatchTransfer(
        spendableNotes: List<SpendableNote>,
        payments: List<BatchTransferPayment>,
        changeAddress: ShieldedAddress,
        outputMode: BatchTransferOutputMode = BatchTransferOutputMode.COMPACT,
        paddingCount: Int = 0
    ): BatchTransferPlan {
        clairveilRequire(spendableNotes.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer input count must be in 1..${ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS}"
        }
        clairveilRequire(spendableNotes.size <= ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer input count exceeds ${ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS}"
        }
        clairveilRequire(payments.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer requires at least one payment"
        }
        clairveilRequire(payments.size <= ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer payment count exceeds ${ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS}"
        }
        clairveilRequire(paddingCount >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer padding count must not be negative"
        }

        val assetId = payments.first().assetId
        clairveilRequire(payments.all { it.assetId == assetId }, ClairveilErrorCode.INVALID_AMOUNT) {
            "All batch transfer payments must use the same asset"
        }
        clairveilRequire(spendableNotes.all { it.note.assetId == assetId }, ClairveilErrorCode.INVALID_AMOUNT) {
            "All batch transfer inputs must use the payment asset"
        }
        clairveilRequire(payments.all { it.amount > BaseUnits.ZERO }, ClairveilErrorCode.INVALID_AMOUNT) {
            "Batch transfer payment amounts must be positive"
        }

        val inputTotal = spendableNotes.fold(BaseUnits.ZERO) { acc, input -> acc + input.note.amount }
        val paymentTotal = payments.fold(BaseUnits.ZERO) { acc, payment -> acc + payment.amount }
        val change = inputTotal - paymentTotal
        clairveilRequire(change >= BaseUnits.ZERO, ClairveilErrorCode.INVALID_AMOUNT) {
            "Batch transfer payment total exceeds selected input total"
        }

        val planned = payments.map { payment ->
            PlannedBatchTransferOutput(
                kind = BatchTransferOutputKind.PAYMENT,
                recipient = payment.recipient,
                assetId = payment.assetId,
                amount = payment.amount,
                disclosureOptions = payment.disclosureOptions
            )
        }.toMutableList()

        if (change > BaseUnits.ZERO) {
            planned += PlannedBatchTransferOutput(
                kind = BatchTransferOutputKind.CHANGE,
                recipient = changeAddress,
                assetId = assetId,
                amount = change
            )
        }

        val effectivePadding = when (outputMode) {
            BatchTransferOutputMode.COMPACT -> {
                clairveilRequire(paddingCount == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Compact batch transfer mode does not permit padding"
                }
                0
            }
            BatchTransferOutputMode.EXACT32 -> ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS - planned.size
        }
        clairveilRequire(effectivePadding >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output count exceeds ${ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS}"
        }
        clairveilRequire(planned.size + effectivePadding <= ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Batch transfer output count exceeds ${ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS}"
        }

        repeat(effectivePadding) {
            planned += PlannedBatchTransferOutput(
                kind = BatchTransferOutputKind.PADDING,
                recipient = changeAddress,
                assetId = assetId,
                amount = BaseUnits.ZERO
            )
        }

        return BatchTransferPlan(
            inputs = spendableNotes.toList(),
            outputs = planned,
            inputTotal = inputTotal,
            paymentTotal = paymentTotal,
            change = change,
            outputMode = outputMode
        )
    }
}
