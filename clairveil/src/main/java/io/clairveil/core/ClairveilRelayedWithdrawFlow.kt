package io.clairveil.core

public class ClairveilRelayedWithdrawFlow(
    private val preparer: ClairveilRelayedWithdrawGateway,
    private val relayer: ClairveilRelayedWithdrawGateway
) {
    public suspend fun prepare(request: RelayedWithdrawPrepareRequest): PreparedWithdrawPayload =
        preparer.prepareWithdrawForRelay(request)

    public suspend fun submit(payload: PreparedWithdrawPayload): TxResult =
        relayer.submitPreparedWithdraw(payload)

    public suspend fun prepareAndSubmit(request: RelayedWithdrawPrepareRequest): RelayedWithdrawResult {
        val payload = prepare(request)
        val tx = submit(payload)
        return RelayedWithdrawResult(preparedPayload = payload, tx = tx)
    }
}
