package io.clairveil.sample.wallet

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.planning.TransferRecipient

internal class TransactionDraft(val mode: Mode, val amount: BaseUnits, val recipient: String, val payments: List<TransferRecipient>, val disclosures: List<TransferDisclosureOptions>, val selfView: Boolean, val autoPlan: Boolean, val autoSign: Boolean, val relayerId: String?, val expirySeconds: Long = 1800, val memo: String? = null) {
    enum class Mode { DEPOSIT, TRANSFER, BATCH, WITHDRAW, RELAY_WITHDRAW }
    override fun toString(): String = "TransactionDraft(<redacted>)"
}
