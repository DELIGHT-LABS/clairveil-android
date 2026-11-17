package io.clairveil.sample.ui

import android.view.View
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.Spinner
import io.clairveil.sample.presentation.SampleState
import io.clairveil.sample.presentation.SampleViewModel

internal class OverviewScreen(private val ui: SampleViews, private val model: SampleViewModel, private val rescan: () -> Unit) : SampleScreen {
    private val content = ui.column()
    override val view = ui.page(content)
    private val account = Spinner(ui.context).apply { tag = "account-selector"; minimumHeight = ui.dp(48) }
    private val transparent = ui.text("--", 26f, bold = true)
    private val shielded = ui.text("--", 26f, bold = true)
    private val counts = ui.text()
    private val status = ui.text()
    private val address: android.widget.TextView
    private val shieldedAddress: android.widget.TextView
    private val disclosureKey: android.widget.TextView
    private val diagnostics: android.widget.TextView
    private val log: android.widget.TextView
    private var session: Any? = null
    private var current: SampleState? = null
    init {
        content.addView(account)
        content.addView(status)
        ui.section(content, "Shielded / available"); content.addView(shielded)
        ui.section(content, "Transparent"); content.addView(transparent)
        content.addView(counts)
        content.addView(
            ui.row().apply {
                addView(ui.button("Refresh & scan", "refresh") { model.refresh() }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(ui.icon(android.R.drawable.ic_menu_rotate, "Rescan from genesis", rescan))
                addView(ui.icon(android.R.drawable.ic_menu_close_clear_cancel, "Cancel operation") { model.cancel() })
            }
        )
        ui.divider(content)
        address = ui.address(content, "Transparent address")
        shieldedAddress = ui.address(content, "Shielded address")
        disclosureKey = ui.address(content, "Disclosure public key")
        diagnostics = ui.address(content, "Runtime")
        log = ui.address(content, "Activity log")
        account.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                val s = current?.session ?: return
                val selected = s.accounts.getOrNull(position) ?: return
                if (selected.id != s.account.id && current?.busy == false) model.selectAccount(selected.id)
            }
        }
    }
    override fun render(state: SampleState) {
        current = state
        val s = state.session
        if (session !== s) {
            session = s
            account.adapter = android.widget.ArrayAdapter(ui.context, android.R.layout.simple_spinner_dropdown_item, s?.accounts?.map { it.label } ?: listOf("No account"))
            account.setSelection(s?.accounts?.indexOfFirst { it.id == s.account.id } ?: 0)
        }
        account.isEnabled = !state.busy && s != null
        status.text = "${s?.profile?.config?.chainId ?: "No network"}\nNode: ${if (state.connected) "connected" else "unverified"}   Prover: ${if (state.proverReady) "ready" else "unverified"}"
        val balance = state.shielded
        shielded.text = when {
            balance == null -> "--"
            !balance.scanComplete -> "Scanning; refresh to continue"
            !balance.isFullyVerified -> "Unverified (${balance.unverifiedNoteCount} notes)"
            else -> ui.amount(state.available, s?.profile?.config?.displayExponent ?: 0, s?.profile?.symbol ?: "")
        }
        transparent.text = ui.amount(state.transparent, s?.profile?.config?.displayExponent ?: 0, s?.profile?.symbol ?: "")
        counts.text = "${state.notes.size} notes   /   ${state.reservations.count { io.clairveil.reservation.NoteReservationPolicy.isActive(it.status) }} reserved inputs"
        address.text = s?.account?.address ?: "--"
        shieldedAddress.text = s?.account?.material?.shieldedAddress?.encoded ?: "--"
        disclosureKey.text = s?.account?.material?.disclosurePublicKey?.compressed?.toHex() ?: "--"
        diagnostics.text = state.diagnostics.ifBlank { "--" }
        log.text = state.log.ifBlank { "--" }
        content.findViewWithTag<android.widget.Button>("refresh").isEnabled = !state.busy && s != null
    }
}
