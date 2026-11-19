package io.clairveil.sample.ui

import android.app.AlertDialog
import android.view.View
import android.widget.AdapterView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import io.clairveil.core.account.ShieldedAddressCodec
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.amount.ClairveilAmountParser
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.encoding.Hex
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.sample.presentation.SampleState
import io.clairveil.sample.presentation.SampleViewModel
import io.clairveil.sample.wallet.TransactionDraft

internal class TransactionScreen(private val ui: SampleViews, private val model: SampleViewModel) : SampleScreen {
    private val content = ui.column()
    override val view = ui.page(content)
    private val modes = TransactionDraft.Mode.entries
    private val mode = ui.spinner(listOf("Deposit", "Transfer", "Batch transfer", "Withdraw", "Relay withdraw"), "transaction-mode")
    private val units = ui.spinner(listOf("Display units", "Base units"), "amount-units")
    private val single = ui.column()
    private val recipientFields = ui.column()
    private val memoFields = ui.column()
    private val targetFields = ui.column()
    private val amount: EditText
    private val recipient: EditText
    private val memo: EditText
    private val batch = ui.column()
    private val rows = ui.column()
    private val payments = mutableListOf<PaymentFields>()
    private val disclosures = ui.column()
    private val disclosureMode = ui.spinner(listOf("Private", "Public", "Recipient encrypted"), "disclosure-mode")
    private val policyChecks = listOf("Amount", "Recipient", "Sender").map { CheckBox(ui.context).apply { text = it; isChecked = true } }
    private val target: EditText
    private val selfView = Switch(ui.context).apply { text = "Self-view disclosure"; isChecked = true; tag = "self-view" }
    private val autoPlan = Switch(ui.context).apply { text = "Auto-plan"; isChecked = true; tag = "auto-plan" }
    private val autoSign = Switch(ui.context).apply { text = "Auto-sign"; isChecked = false; tag = "auto-sign" }
    private val relayers = ui.spinner(emptyList(), "relayer")
    private val ttl: EditText
    private val prepare: android.widget.Button
    private val phase = ui.text()
    private var state = SampleState()
    private var session: Any? = null
    private data class PaymentFields(val container: LinearLayout, val address: EditText, val amount: EditText, val target: EditText)
    init {
        ui.section(content, "Transaction")
        content.addView(mode); content.addView(units)
        amount = ui.field(single, "Amount", "amount", numeric = true).apply { setText("1") }
        recipient = ui.field(recipientFields, "Recipient", "recipient", multiline = true)
        recipientFields.addView(ui.button("Fill development address", "use-recipient") { fillRecipient() })
        single.addView(recipientFields)
        memo = ui.field(memoFields, "Memo", "memo")
        single.addView(memoFields)
        content.addView(single)
        batch.addView(rows)
        batch.addView(
            ui.row().apply {
                addView(ui.button("Add payment", "add-payment") { addPayment() }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(ui.button("16 self outputs", "batch-split") { preset(16, true) }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        )
        batch.addView(ui.button("32 recipient outputs", "batch-capacity") { preset(32, false) })
        content.addView(batch)
        ui.section(disclosures, "Disclosure")
        disclosures.addView(disclosureMode)
        disclosures.addView(ui.row().apply { policyChecks.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) } })
        target = ui.field(targetFields, "Recipient disclosure public key (hex)", "disclosure-target", multiline = true)
        disclosures.addView(targetFields)
        disclosures.addView(selfView)
        content.addView(disclosures)
        ui.section(content, "Execution")
        content.addView(autoPlan); content.addView(autoSign); content.addView(relayers)
        ttl = ui.field(content, "Expiry (seconds)", "expiry", numeric = true).apply { setText("1800") }
        prepare = ui.button("Prepare transaction", "prepare") { start() }
        content.addView(prepare); content.addView(phase)
        mode.onItemSelectedListener = selection { updateVisibility(); fillRecipient() }
        disclosureMode.onItemSelectedListener = selection { updateVisibility() }
        addPayment(); addPayment(); updateVisibility()
    }
    private fun selectedMode() = modes[mode.selectedItemPosition.coerceAtLeast(0)]
    private fun updateVisibility() {
        val value = selectedMode()
        single.visibility = if (value == TransactionDraft.Mode.BATCH) View.GONE else View.VISIBLE
        batch.visibility = if (value == TransactionDraft.Mode.BATCH) View.VISIBLE else View.GONE
        recipientFields.visibility = if (value == TransactionDraft.Mode.DEPOSIT) View.GONE else View.VISIBLE
        memoFields.visibility = if (value == TransactionDraft.Mode.DEPOSIT || value == TransactionDraft.Mode.TRANSFER) View.VISIBLE else View.GONE
        disclosures.visibility = if (value == TransactionDraft.Mode.TRANSFER || value == TransactionDraft.Mode.BATCH) View.VISIBLE else View.GONE
        targetFields.visibility = if (disclosureMode.selectedItemPosition == 2 && value != TransactionDraft.Mode.BATCH) View.VISIBLE else View.GONE
        payments.forEach { it.target.visibility = if (disclosureMode.selectedItemPosition == 2) View.VISIBLE else View.GONE }
        relayers.visibility = if (value == TransactionDraft.Mode.RELAY_WITHDRAW) View.VISIBLE else View.GONE
    }
    private fun fillRecipient() {
        val s = state.session ?: return
        val other = s.accounts.firstOrNull { it.id != s.account.id } ?: return
        recipient.setText(if (selectedMode() in listOf(TransactionDraft.Mode.WITHDRAW, TransactionDraft.Mode.RELAY_WITHDRAW)) s.account.address else other.material.shieldedAddress.encoded)
        target.setText(other.material.disclosurePublicKey?.compressed?.toHex().orEmpty())
    }
    private fun addPayment(address: String = "", amount: String = "1") {
        if (payments.size >= 32) return
        val container = ui.column()
        val addressField = ui.field(container, "Recipient ${payments.size + 1}", "batch-address-${payments.size}", multiline = true)
        val amountField = ui.field(container, "Amount", "batch-amount-${payments.size}", numeric = true)
        val key = ui.field(container, "Disclosure public key (hex)", "batch-key-${payments.size}", multiline = true)
        val fields = PaymentFields(container, addressField, amountField, key)
        container.addView(ui.icon(android.R.drawable.ic_menu_delete, "Remove payment") { payments.remove(fields); rows.removeView(container) })
        ui.divider(container)
        addressField.setText(address.ifBlank { state.session?.accounts?.firstOrNull { it.id != state.session?.account?.id }?.material?.shieldedAddress?.encoded.orEmpty() })
        amountField.setText(amount)
        payments += fields; rows.addView(container); updateVisibility()
    }
    private fun preset(count: Int, self: Boolean) {
        val s = state.session ?: return
        val account = if (self) s.account else s.accounts.first { it.id != s.account.id }
        rows.removeAllViews(); payments.clear(); units.setSelection(1)
        repeat(count) { addPayment(account.material.shieldedAddress.encoded, if (self) "2" else "1") }
    }
    private fun disclosure(address: String, key: String): TransferDisclosureOptions {
        if (disclosureMode.selectedItemPosition == 0) return TransferDisclosureOptions.allPrivate()
        val bitmap = policyChecks.mapIndexed { i, check -> if (check.isChecked) 1 shl i else 0 }.sum()
        require(bitmap != 0) { "Select at least one disclosure field" }
        val policy = TransferDisclosurePolicy.fromWireValue(bitmap)
        if (disclosureMode.selectedItemPosition == 1) return TransferDisclosureOptions.publicDisclosure(policy)
        val target = key.trim().ifBlank { state.session?.accounts?.firstOrNull { it.material.shieldedAddress.encoded == address }?.material?.disclosurePublicKey?.compressed?.toHex().orEmpty() }
        return TransferDisclosureOptions.recipientEncrypted(policy, Hex.decode(target))
    }
    private fun start() {
        try {
            val s = requireNotNull(state.session) { "Import a development profile first" }
            fun parse(value: String): BaseUnits = ClairveilAmountParser.parseAmount(value, s.profile.config.denom, if (units.selectedItemPosition == 1) 0 else s.profile.config.displayExponent)
            val selected = selectedMode()
            val recipients = when (selected) {
                TransactionDraft.Mode.BATCH -> payments.map { TransferRecipient(ShieldedAddressCodec.decode(it.address.text.toString().trim()), s.asset, parse(it.amount.text.toString())) }
                TransactionDraft.Mode.TRANSFER -> listOf(TransferRecipient(ShieldedAddressCodec.decode(recipient.text.toString().trim()), s.asset, parse(amount.text.toString()), memo.text.toString().takeIf { it.isNotBlank() }))
                else -> emptyList()
            }
            val options = recipients.mapIndexed { index, payment -> disclosure(payment.address.encoded, if (selected == TransactionDraft.Mode.BATCH) payments[index].target.text.toString() else target.text.toString()) }
            val availableRelayers = s.accounts.filter { it.id != s.account.id }
            val draft = TransactionDraft(selected, if (selected == TransactionDraft.Mode.BATCH) BaseUnits.ZERO else parse(amount.text.toString()), recipient.text.toString().trim(), recipients, options, selfView.isChecked, autoPlan.isChecked, autoSign.isChecked, availableRelayers.getOrNull(relayers.selectedItemPosition)?.id, ttl.text.toString().toLong().also { require(it in 60..3600) }, memo.text.toString().takeIf { it.isNotBlank() })
            val consent = buildString {
                appendLine("${s.account.label} / ${s.profile.config.chainId}\n${draft.mode}")
                if (recipients.isEmpty()) appendLine("${draft.amount} ${s.asset.value} → ${if (selected == TransactionDraft.Mode.DEPOSIT) s.account.material.shieldedAddress.encoded else draft.recipient}")
                recipients.forEachIndexed { i, p ->
                    appendLine("${p.amount} ${p.assetId.value} → ${p.address.encoded}")
                    appendLine("Disclosure: ${options[i].mode} / ${options[i].policy}")
                    if (options[i].targetPubKey.isNotEmpty()) appendLine("Disclosure key: ${Hex.encode(options[i].targetPubKey)}")
                }
                appendLine("Private witness to: ${s.profile.prover}")
                appendLine("Approval lifetime: ${draft.expirySeconds} seconds")
                if (recipients.isNotEmpty()) appendLine("Self-view disclosure: ${draft.selfView}")
                appendLine("${s.profile.feeLabel} per transaction: ${s.profile.config.feeAmount}")
                if (selected == TransactionDraft.Mode.RELAY_WITHDRAW) appendLine("Final withdrawal payer: ${availableRelayers.single { it.id == draft.relayerId }.address}. Helpers are user-paid.")
                append(if (!draft.autoSign) "Each transaction requires separate approval." else if (draft.autoPlan) "Authorize up to 32 signed transactions for this request." else "Authorize one signed transaction.")
            }
            AlertDialog.Builder(ui.context).setTitle(if (draft.autoSign) "Approve signing" else "Allow proof preparation").setMessage(consent).setNegativeButton("Cancel", null).setPositiveButton("Continue") { _, _ -> model.start(draft) }.show()
        } catch (error: Exception) { AlertDialog.Builder(ui.context).setTitle("Invalid transaction").setMessage(error.message?.take(300)).setPositiveButton("OK", null).show() }
    }
    override fun render(state: SampleState) {
        this.state = state
        if (session !== state.session) {
            session = state.session
            val candidates = state.session?.accounts.orEmpty().filter { it.id != state.session?.account?.id }
            relayers.adapter = android.widget.ArrayAdapter(ui.context, android.R.layout.simple_spinner_dropdown_item, candidates.map { it.label })
            candidates.indexOfFirst { it.id == "relayer" }.takeIf { it >= 0 }?.let { relayers.setSelection(it) }
            fillRecipient()
            if (payments.all { it.address.text.isBlank() }) payments.forEach { it.address.setText(state.session?.accounts?.firstOrNull { a -> a.id != state.session.account.id }?.material?.shieldedAddress?.encoded.orEmpty()) }
        }
        prepare.isEnabled = !state.busy && state.connected && state.proverReady && state.shielded?.runtime?.schedule?.halted == false
        phase.text = state.phase
        mode.isEnabled = !state.busy; autoPlan.isEnabled = !state.busy; autoSign.isEnabled = !state.busy; relayers.isEnabled = !state.busy
    }
    private fun selection(action: () -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = action()
    }
}
