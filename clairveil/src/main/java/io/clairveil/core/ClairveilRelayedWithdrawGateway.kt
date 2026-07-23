package io.clairveil.core

public interface ClairveilRelayedWithdrawGateway : ClairveilChainGateway {
    public suspend fun prepareWithdrawForRelay(request: RelayedWithdrawPrepareRequest): PreparedWithdrawPayload =
        prepareWithdrawForRelay(
            amount = request.amount,
            transparentRecipient = request.transparentRecipient,
            material = request.material,
            expiresAtUnix = request.expiresAtUnix
        )

    public suspend fun prepareWithdrawForRelay(
        amount: BaseUnits,
        transparentRecipient: String,
        material: PrivacyMaterial,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): PreparedWithdrawPayload

    public suspend fun submitPreparedWithdraw(
        payload: PreparedWithdrawPayload,
        chainNowUnix: Long
    ): TxResult =
        submitPreparedWithdraw(PreparedWithdrawSubmitRequest(payload, chainNowUnix))

    public suspend fun submitPreparedWithdraw(payload: PreparedWithdrawPayload): TxResult =
        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Relayed withdraw submission requires chainNowUnix from the latest chain block time."
        )
}
