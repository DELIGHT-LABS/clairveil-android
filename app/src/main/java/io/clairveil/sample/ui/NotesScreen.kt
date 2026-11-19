package io.clairveil.sample.ui

import android.view.View
import android.widget.AdapterView
import io.clairveil.sample.presentation.SampleState

internal class NotesScreen(private val ui: SampleViews) : SampleScreen {
    private val content = ui.column()
    override val view = ui.page(content)
    private val filter = ui.spinner(listOf("All notes", "Verified unspent", "Spent", "Unverified / unknown", "Reservations"), "note-filter")
    private val list = ui.column()
    private var state = SampleState()
    private var rendered = Long.MIN_VALUE
    init {
        ui.section(content, "Notes & reservations"); content.addView(filter); content.addView(list)
        filter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { rendered = Long.MIN_VALUE; render(state) }
        }
    }
    override fun render(state: SampleState) {
        this.state = state
        if (rendered == state.revision) return
        rendered = state.revision; list.removeAllViews()
        if (filter.selectedItemPosition == 4) {
            state.reservations.forEach { record ->
                list.addView(ui.text("${record.status.wireValue} / ${record.kind}", 14f, bold = true))
                list.addView(ui.text("${record.amount} base units\nOperation: ${record.operationId}\nAttempts: ${record.broadcastAttemptCount}\nLease until: ${record.leaseUntilMillis}", 12f, mono = true))
                if (record.submittedTxHash.isNotBlank()) list.addView(ui.text(record.submittedTxHash, 12f, mono = true))
                ui.divider(list)
            }
        } else {
            state.notes.filter { when (filter.selectedItemPosition) { 1 -> it.state == io.clairveil.storage.NoteSpendState.VERIFIED_UNSPENT; 2 -> it.state == io.clairveil.storage.NoteSpendState.SPENT; 3 -> it.state in setOf(io.clairveil.storage.NoteSpendState.UNVERIFIED, io.clairveil.storage.NoteSpendState.UNKNOWN); else -> true } }.forEach { note ->
                list.addView(ui.text("${note.note.amount.value} ${state.session?.asset?.value.orEmpty()}", 17f, bold = true))
                list.addView(ui.text("${note.state.name}\nHeight: ${note.source?.height ?: "--"}", 12f))
                list.addView(ui.text("Commitment\n${note.commitment.toHex()}\nNullifier\n${note.nullifier?.toHex().orEmpty()}", 12f, mono = true))
                val hash = note.source?.txHash?.let { if (state.session?.maroo != null) it.removePrefix("0x").uppercase() else it }
                if (hash != null) list.addView(ui.button("Copy transaction hash", "note-tx-copy") { ui.copy("Transaction hash", hash) })
                ui.divider(list)
            }
        }
        if (list.childCount == 0) list.addView(ui.text("No records"))
    }
}
