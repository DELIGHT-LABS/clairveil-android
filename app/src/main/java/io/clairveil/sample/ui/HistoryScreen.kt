package io.clairveil.sample.ui

import android.widget.CheckBox
import io.clairveil.sample.presentation.SampleState
import io.clairveil.sample.presentation.SampleViewModel

internal class HistoryScreen(private val ui: SampleViews, private val model: SampleViewModel) : SampleScreen {
    private val content = ui.column()
    override val view = ui.page(content)
    private val hash: android.widget.EditText
    private val key: android.widget.EditText
    private val current = CheckBox(ui.context).apply { text = "Use selected account disclosure key"; isChecked = true }
    private val plane = ui.spinner(listOf("User disclosure", "Self-view disclosure"), "disclosure-plane")
    private val result = ui.text("", 12f, mono = true)
    private val history = ui.column()
    private val verify: android.widget.Button
    private var rendered = Long.MIN_VALUE
    private var account: io.clairveil.sample.wallet.SampleSession? = null
    init {
        ui.section(content, "Disclosure inspector")
        hash = ui.field(content, "Transaction hash", "inspect-hash", multiline = true)
        content.addView(plane); content.addView(current)
        key = ui.field(content, "Custom disclosure private key (hex)", "inspect-key", secret = true)
        verify = ui.button("Verify disclosure", "inspect") {
            val secret = key.text.toString().takeIf { it.isNotBlank() }
            key.text.clear()
            model.inspectDisclosure(hash.text.toString(), secret, current.isChecked, plane.selectedItemPosition == 1) { result.text = it }
        }
        content.addView(verify); content.addView(result)
        ui.divider(content); ui.section(content, "Transactions"); content.addView(history)
    }
    override fun render(state: SampleState) {
        if (account !== state.session) {
            account = state.session
            result.text = ""
            key.text.clear()
            hash.text.clear()
        }
        verify.isEnabled = !state.busy && state.session != null
        if (rendered == state.revision) return
        rendered = state.revision; history.removeAllViews()
        for (row in state.history) {
            val tx = row.optString("hash")
            history.addView(ui.text("${row.getString("action")} / ${row.getString("status")}", 14f, bold = true))
            history.addView(ui.text("Owner: ${row.getString("owner")}   Payer: ${row.getString("payer")}\nHeight: ${row.optLong("height")}", 12f))
            if (tx.isNotBlank()) {
                history.addView(ui.text(tx, 12f, mono = true))
                history.addView(
                    ui.row().apply {
                        addView(ui.icon(android.R.drawable.ic_menu_save, "Copy transaction hash") { ui.copy("Transaction hash", tx) })
                        addView(ui.button("Inspect", "history-inspect") { hash.setText(tx); view.smoothScrollTo(0, 0) })
                    }
                )
            }
            if (row.optString("error").isNotBlank()) history.addView(ui.text(row.getString("error"), 12f))
            ui.divider(history)
        }
        if (state.history.isEmpty()) history.addView(ui.text("No transactions"))
    }
}
