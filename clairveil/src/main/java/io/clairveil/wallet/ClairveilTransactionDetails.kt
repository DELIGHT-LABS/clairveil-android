package io.clairveil.wallet

import io.clairveil.core.amount.Amount128
import io.clairveil.core.asset.AssetId
import io.clairveil.core.planning.TransferRecipient

/** Local approval metadata, not public chain data. Contains no note randomness, private keys or witness. */
public class ClairveilTransactionDetails internal constructor(
    public val asset: AssetId,
    public val inputCount: Int,
    payments: List<TransferRecipient>,
    public val publicAmount: Amount128?,
    principal: ByteArray
) {
    private val outputs = payments.toList()
    private val target = principal.copyOf()
    public val payments: List<TransferRecipient> get() = outputs.toList()

    /** Deposit funding account or withdraw recipient bytes. Empty for private transfers. */
    public val principal: ByteArray get() = target.copyOf()
    override fun toString(): String = "ClairveilTransactionDetails(<redacted>)"
}
