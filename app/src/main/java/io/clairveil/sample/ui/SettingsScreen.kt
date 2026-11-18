package io.clairveil.sample.ui

import io.clairveil.sample.presentation.SampleState
import io.clairveil.sample.presentation.SampleViewModel

internal class SettingsScreen(private val ui: SampleViews, private val model: SampleViewModel, importProfile: () -> Unit, importMaroo: () -> Unit) : SampleScreen {
    private val content = ui.column()
    override val view = ui.page(content)
    private val rest: android.widget.EditText
    private val prover: android.widget.EditText
    private val pins: android.widget.TextView
    private val apply: android.widget.Button
    private val replay: android.widget.Button
    private val simulate: android.widget.Button
    private val marooResult: android.widget.TextView
    private var session: Any? = null
    init {
        ui.section(content, "Development profile")
        content.addView(ui.button("Import profile", "import-profile", importProfile))
        rest = ui.field(content, "Cosmos REST origin", "rest-endpoint")
        prover = ui.field(content, "Trusted Prover origin", "prover-endpoint")
        apply = ui.button("Apply endpoints", "apply-endpoints") {
            val node = rest.text.toString()
            val target = prover.text.toString().trim().trimEnd('/')
            if (target == model.state.value.session?.profile?.prover) {
                model.updateEndpoints(node, target)
            } else {
                android.app.AlertDialog.Builder(ui.context).setTitle("Trust new Prover?")
                    .setMessage("Future proofs will send private note data to $target. The previous server's token will not be forwarded.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Trust Prover") { _, _ -> model.updateEndpoints(node, target) }.show()
            }
        }
        content.addView(apply); pins = ui.address(content, "Trusted deployment")
        ui.section(content, "Maroo testnet · EVM 450815")
        replay = ui.button("Replay confirmed 50 tOKRW deposit", "maroo-replay", model::replayMaroo)
        simulate = ui.button("Simulate new deposit from profile", "maroo-simulate", importMaroo)
        content.addView(replay)
        content.addView(simulate)
        marooResult = ui.text("", 14f)
        content.addView(marooResult)
    }
    override fun render(state: SampleState) {
        val s = state.session
        if (session !== s) { session = s; rest.setText(s?.profile?.config?.restEndpoint.orEmpty()); prover.setText(s?.profile?.prover.orEmpty()) }
        pins.text = s?.let { "Chain: ${it.profile.config.chainId}\nAccount prefix: ${it.profile.config.accountPrefix}\nAsset: ${it.asset.value}\nFee: ${it.profile.config.feeAmount}\nGas limit: ${it.profile.config.gasLimit}\nManifest SHA-256:\n${it.profile.artifacts.manifestHash.toHex()}\nGenesis nonce:\n${it.profile.trust.networkNonce.toHex()}\nInitial height: ${it.profile.trust.initialHeight}\nCircuit set: ${it.profile.trust.circuitIdentity.circuitSetId}\nArtifacts: development-only" } ?: "No profile"
        replay.isEnabled = !state.busy
        simulate.isEnabled = !state.busy
        marooResult.text = state.marooResult
        apply.isEnabled = !state.busy && s != null
        content.findViewWithTag<android.widget.Button>("import-profile").isEnabled = !state.busy
    }
}
