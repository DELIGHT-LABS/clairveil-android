package io.clairveil.sample

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.clairveil.sample.maroo.MarooTestnet
import io.clairveil.sample.presentation.SampleViewModel
import io.clairveil.sample.ui.HistoryScreen
import io.clairveil.sample.ui.NotesScreen
import io.clairveil.sample.ui.OverviewScreen
import io.clairveil.sample.ui.SampleScreen
import io.clairveil.sample.ui.SampleViews
import io.clairveil.sample.ui.SettingsScreen
import io.clairveil.sample.ui.TransactionScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class MainActivity : ComponentActivity() {
    internal val model: SampleViewModel by viewModels()
    private lateinit var ui: SampleViews
    private lateinit var screens: List<SampleScreen>
    private lateinit var body: FrameLayout
    private val nav = mutableListOf<LinearLayout>()
    private var selected = 0
    private var approvalId: String? = null
    private var approval: AlertDialog? = null
    private val importProfile = profilePicker(false)
    private val importMaroo = profilePicker(true)

    private fun profilePicker(maroo: Boolean) = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                try {
                    val raw = withContext(Dispatchers.IO) {
                        requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(output.size() + count <= 2097152) { "Profile exceeds 2 MiB" }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }
                    if (maroo) {
                        val profile = try {
                            withContext(Dispatchers.Default) { MarooTestnet.SimulationProfile.parse(raw) }
                        } finally { raw.fill(0) }
                        AlertDialog.Builder(this@MainActivity).setTitle("Simulate Maroo deposit?")
                            .setMessage("Send a disposable note witness to ${profile.proverOrigin} and simulate ${profile.amount} atokrw from ${profile.sender} on Maroo testnet. No signature is required.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Trust and simulate") { _, _ -> model.simulateMaroo(profile) }.show()
                    } else {
                        model.importProfile(raw)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val detail = if (maroo) {
                        "Select a Maroo simulation profile with the four matching verification keys and manifest."
                    } else {
                        "Select a valid development profile under 2 MiB."
                    }
                    AlertDialog.Builder(this@MainActivity).setTitle("Import failed").setMessage(detail).setPositiveButton("OK", null).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.light(Color.WHITE, Color.DKGRAY), SystemBarStyle.light(Color.WHITE, Color.DKGRAY))
        ui = SampleViews(this)
        val root = ui.column().apply { setBackgroundColor(Color.WHITE) }
        root.addView(
            ui.row().apply {
                setPadding(ui.dp(20), ui.dp(10), ui.dp(8), ui.dp(8))
                addView(ui.column().apply { addView(ui.text("Clairveil", 21f, bold = true)); addView(ui.text("SDK SAMPLE / DEVELOPMENT", 10f).apply { setTextColor(ui.muted) }) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(ui.icon(android.R.drawable.ic_popup_sync, "Refresh and scan") { model.refresh() })
            }
        )
        val phase = ui.text("Loading", 12f).apply { tag = "phase"; setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(6)); setTextColor(ui.muted) }
        root.addView(phase)
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true; visibility = View.INVISIBLE }
        root.addView(progress, LinearLayout.LayoutParams(-1, ui.dp(3)))
        body = FrameLayout(this); root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        screens = listOf(
            OverviewScreen(ui, model) { AlertDialog.Builder(this).setTitle("Rescan from genesis?").setMessage("The note checkpoint will be rebuilt. Reservations and transaction records are retained.").setNegativeButton("Cancel", null).setPositiveButton("Rescan") { _, _ -> model.rescan() }.show() },
            TransactionScreen(ui, model),
            NotesScreen(ui),
            HistoryScreen(ui, model),
            SettingsScreen(
                ui,
                model,
                { importProfile.launch(arrayOf("application/json", "text/plain", "*/*")) },
                { importMaroo.launch(arrayOf("application/json", "text/plain", "*/*")) }
            )
        )
        screens.forEach { body.addView(it.view, FrameLayout.LayoutParams(-1, -1)) }
        val bottom = ui.row()
        val icons = listOf(android.R.drawable.ic_lock_lock, android.R.drawable.ic_menu_send, android.R.drawable.ic_menu_agenda, android.R.drawable.ic_menu_recent_history, android.R.drawable.ic_menu_manage)
        listOf("Wallet", "Send", "Notes", "History", "Setup").forEachIndexed { index, label ->
            val item = ui.column().apply {
                tag = "nav-${label.lowercase()}"; gravity = android.view.Gravity.CENTER
                addView(ui.icon(icons[index], label) { select(index) }.apply { layoutParams = LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)); setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)) })
                addView(ui.text(label, 10f).apply { gravity = android.view.Gravity.CENTER; setPadding(0, 0, 0, 0); setTextIsSelectable(false) })
                setOnClickListener { select(index) }
            }
            nav += item; bottom.addView(item, LinearLayout.LayoutParams(0, ui.dp(62), 1f))
        }
        root.addView(View(this).apply { setBackgroundColor(Color.LTGRAY) }, LinearLayout.LayoutParams(-1, ui.dp(1))); root.addView(bottom)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()); val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom)); insets
        }
        setContentView(root); select(savedInstanceState?.getInt("page") ?: 0)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { state ->
                    phase.text = state.phase; progress.visibility = if (state.busy) View.VISIBLE else View.INVISIBLE
                    screens.forEach { it.render(state) }
                    if (state.session == null && !state.busy) select(4)
                    val pending = state.approval
                    if (pending == null) { approval?.dismiss(); approval = null; approvalId = null } else if (approvalId != pending.id) {
                        approval?.dismiss(); approvalId = pending.id
                        val text = ui.text(pending.summary, 12f, mono = true).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8)) }
                        approval = AlertDialog.Builder(this@MainActivity).setTitle(pending.title).setView(android.widget.ScrollView(this@MainActivity).apply { addView(text) }).setNegativeButton("Decline") { _, _ -> model.approve(pending.id, false) }.setPositiveButton("Approve") { _, _ -> model.approve(pending.id, true) }.setOnCancelListener { model.approve(pending.id, false) }.show()
                    }
                    state.message?.let { message ->
                        model.clearMessage()
                        AlertDialog.Builder(this@MainActivity).setTitle("Operation stopped").setMessage(message).setNeutralButton("Copy") { _, _ -> ui.copy("Error", message) }.setPositiveButton("OK", null).show()
                    }
                }
            }
        }
    }
    private fun select(index: Int) {
        selected = index.coerceIn(screens.indices)
        screens.forEachIndexed { i, screen -> screen.view.visibility = if (i == selected) View.VISIBLE else View.GONE }
        nav.forEachIndexed { i, view -> view.setBackgroundColor(if (i == selected) Color.rgb(237, 245, 241) else Color.WHITE) }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putInt("page", selected); super.onSaveInstanceState(outState) }
    override fun onDestroy() { approval?.dismiss(); approval = null; super.onDestroy() }
}
