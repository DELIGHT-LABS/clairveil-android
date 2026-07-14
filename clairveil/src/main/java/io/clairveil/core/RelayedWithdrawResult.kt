package io.clairveil.core

public data class RelayedWithdrawResult(
    public val preparedPayload: PreparedWithdrawPayload,
    public val tx: TxResult
)
