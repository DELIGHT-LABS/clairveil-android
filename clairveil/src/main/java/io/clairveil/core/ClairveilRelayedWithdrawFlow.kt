package io.clairveil.core

public class ClairveilRelayedWithdrawFlow(
    private val preparer: ClairveilRelayedWithdrawGateway,
    private val relayer: ClairveilRelayedWithdrawGateway
) {
    public suspend fun prepare(request: RelayedWithdrawPrepareRequest): PreparedWithdrawPayload =
        preparer.prepareWithdrawForRelay(request)

    public suspend fun submit(payload: PreparedWithdrawPayload, chainNowUnix: Long): TxResult =
        relayer.submitPreparedWithdraw(payload, chainNowUnix)

    public suspend fun prepareAndSubmit(
        request: RelayedWithdrawPrepareRequest,
        chainNowUnix: Long
    ): RelayedWithdrawResult {
        val payload = prepare(request)
        val tx = submit(payload, chainNowUnix)
        return RelayedWithdrawResult(preparedPayload = payload, tx = tx)
    }
}
