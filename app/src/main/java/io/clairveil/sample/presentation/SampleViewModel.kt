package io.clairveil.sample.presentation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.clairveil.core.amount.Amount128
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Bech32
import io.clairveil.sample.data.SampleDatabase
import io.clairveil.sample.data.SampleVault
import io.clairveil.sample.maroo.MarooTestnet
import io.clairveil.sample.wallet.DevelopmentAccount
import io.clairveil.sample.wallet.DisclosureInspector
import io.clairveil.sample.wallet.SampleProfile
import io.clairveil.sample.wallet.SampleSession
import io.clairveil.sample.wallet.SampleTransactionRunner
import io.clairveil.sample.wallet.TransactionDraft
import io.clairveil.sample.wallet.reconcileMarooHistory
import io.clairveil.wallet.ClairveilPreparedTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class SampleViewModel(application: Application) : AndroidViewModel(application) {
    private val database = SampleDatabase(application)
    private val vault = SampleVault(application)
    private val mutable = MutableStateFlow(SampleState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var answer: CompletableDeferred<Boolean>? = null

    init {
        launchWork("Loading profile") {
            val bootstrap = File(application.filesDir, "local-bootstrap.json")
            val bytes = withContext(Dispatchers.IO) {
                if (bootstrap.isFile) {
                    require(bootstrap.length() in 1..2097152) { "Invalid development profile size" }
                    bootstrap.readBytes()
                } else {
                    vault.read("profile")
                }
            }
            if (bytes != null) {
                try {
                    configure(bytes, null)
                    withContext(Dispatchers.IO) { check(!bootstrap.exists() || bootstrap.delete()) { "Failed to remove imported development profile" } }
                } finally { bytes.fill(0) }
            }
            if (mutable.value.session != null) refreshInternal() else mutate { it.copy(phase = "No profile") }
        }
    }
    fun importProfile(bytes: ByteArray) = launchWork("Importing profile") { try { configure(bytes, null); refreshInternal() } finally { bytes.fill(0) } }
    fun selectAccount(id: String) = launchWork("Switching account") { val bytes = withContext(Dispatchers.IO) { requireNotNull(vault.read("profile")) }; try { configure(bytes, id); refreshInternal() } finally { bytes.fill(0) } }
    fun updateEndpoints(rest: String, prover: String) = launchWork("Updating endpoints") {
        val s = session()
        val bytes = SampleProfile.withEndpoints(s.profile.json, rest, prover)
        try { configure(bytes, s.account.id); refreshInternal() } finally { bytes.fill(0) }
    }
    private suspend fun configure(bytes: ByteArray, accountId: String?) {
        var candidate: SampleSession? = null
        try {
            val next = withContext(Dispatchers.IO) {
                val profile = SampleProfile.parse(bytes)
                val selected = accountId ?: vault.read("selected:${profile.id}")?.decodeToString()
                val index = vault.indexKey(profile.id)
                val session = try { SampleSession.create(profile, selected, database, index) } finally { index.fill(0) }
                candidate = session
                vault.write("profile", bytes)
                vault.write("selected:${profile.id}", session.account.id.encodeToByteArray())
                session
            }
            mutable.value.session?.close()
            mutate { SampleState(session = next, busy = true, phase = "Connecting", revision = it.revision + 1) }
            candidate = null
        } finally {
            candidate?.close()
        }
    }
    fun replayMaroo() = marooCheck("Replaying historical deposit") {
        MarooTestnet.replayDeposit()
        "Historical eth_call returned true at block ${MarooTestnet.HISTORICAL_BLOCK - 1}."
    }

    fun simulateMaroo(profile: MarooTestnet.SimulationProfile) = marooCheck("Preparing new Maroo deposit") {
        MarooTestnet.simulateDeposit(profile)
        "New proof verified locally. Maroo eth_call returned true for ${profile.amount} atokrw."
    }

    fun simulateMarooLocal() = marooCheck("Simulating local deposit") {
        val s = session()
        val local = requireNotNull(s.maroo)
        require(local.rpc.getChainId() == local.abi.deployment.evmChainId) { "Unexpected local EVM network" }
        val expiry = System.currentTimeMillis() / 1000 + 900
        s.wallet.prepareDeposit(s.asset, Amount128.parse("1").toBaseUnits(), expiry).use { step ->
            try {
                step.proof.requireFresh(s.profile.artifacts.snapshot(s.wallet.runtime()), System.currentTimeMillis() / 1000)
                val call = local.abi.encode(step.proof, s.account.address)
                local.abi.validateSimulation(local.rpc.simulate(s.account.address, call))
            } finally {
                step.discard()
                s.journal.status(step.operationId, "discarded")
            }
        }
        "Local eth_call verified 1 aokrw. Use Send → Deposit to create a note."
    }

    private fun marooCheck(label: String, check: suspend () -> String) {
        val previousPhase = mutable.value.phase
        launchWork(label) {
            mutate { it.copy(marooResult = label) }
            val result = try {
                withContext(Dispatchers.IO) { check() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                "Maroo check failed: " + (error.message?.take(240) ?: error.javaClass.simpleName)
            }
            mutate { it.copy(marooResult = result, phase = previousPhase) }
        }
    }

    fun refresh() = launchWork("Synchronizing") { refreshInternal() }
    fun rescan() = launchWork("Rescanning") { session().notes.resetScan(); refreshInternal() }
    private suspend fun refreshInternal() = withContext(Dispatchers.IO) {
        val s = session()
        var balance = s.wallet.refreshBalance(s.asset)
        val history = s.journal.list()
        val maroo = s.maroo
        if (maroo != null) {
            if (s.reconcileMarooHistory(maroo, history, balance)) balance = s.wallet.refreshBalance(s.asset)
        } else {
            for (row in history.filter { it.optString("hash").isNotEmpty() && it.optString("status") in setOf("unknown", "submitted", "broadcasting") }) {
                val receipt = optionalQuery { s.receipt(row.getString("hash")) } ?: continue
                s.journal.status(row.getString("id"), if (receipt.code == 0) "confirmed" else "failed_on_chain", requireNotNull(receipt.height))
            }
        }
        val runtime = balance.runtime
        val phase = when {
            !balance.scanComplete -> "Scan has more pages"
            !balance.isFullyVerified -> "Waiting for spent status"
            runtime.schedule.halted -> "Privacy transactions halted"
            else -> "Ready"
        }
        // Bank, prover and journal receipt lookups are independent of this verified shielded snapshot.
        mutate { it.copy(connected = true, shielded = balance, phase = phase, transparent = null, proverReady = false, revision = it.revision + 1) }
        val bank = optionalQuery { s.bank(s.account.address) }
        val tree = optionalQuery { s.client.queries.getTreeStateAtHeight(runtime.stateHeight) }
        val reserve = optionalQuery { s.client.queries.getReserve(s.profile.config.denom) }
        val ready = optionalQuery { s.prover.readiness().let { it.isReady && it.supportsAuditField } } == true
        val cursor = balance.cursor
        val reservations = s.reservations.listReservations()
        val updatedHistory = s.journal.list()
        mutate {
            it.copy(connected = true, proverReady = ready, phase = phase, transparent = bank, shielded = balance, reservations = reservations, history = updatedHistory, diagnostics = "chain=${s.profile.config.chainId}\nheight=${runtime.stateHeight}\naudit_epoch=${runtime.auditKey.epoch}\nhalted=${runtime.schedule.halted}\ntree_root=${tree?.root?.toHex() ?: "--"}\ntree_size=${tree?.size ?: "--"}\nreserve=${reserve?.moduleBalance ?: "--"}\nreserve_invariant=${reserve?.invariantHolds ?: "--"}\ncursor=${cursor.height}/${cursor.globalSequence}/${cursor.outputIndex}\nprover_ready=$ready\nprofile=${s.profile.id}\nwallet_transport=${if (s.maroo != null) "maroo_local_evm_815" else "cosmos"}", revision = it.revision + 1)
        }
    }
    private suspend fun <T> optionalQuery(block: suspend () -> T): T? = try { block() } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
    fun start(draft: TransactionDraft) = launchWork("Preparing") {
        SampleTransactionRunner(session(), { phase -> mutate { it.copy(phase = phase) } }, ::log, ::confirm, ::refreshInternal).execute(draft)
    }

    private suspend fun confirm(step: ClairveilPreparedTransaction, payer: DevelopmentAccount, number: Int): Boolean {
        val s = session()
        val summary = buildString {
            appendLine("Step $number / ${step.action}")
            appendLine("Fee payer: ${payer.label}\n${payer.address}")
            appendLine("${s.profile.feeLabel}: ${s.profile.config.feeAmount}\nGas limit: ${s.profile.config.gasLimit}")
            step.details.publicAmount?.let { appendLine("Public amount (base): $it") }
            if (step.details.principal.isNotEmpty()) {
                val principal = if (s.maroo != null) {
                    "0x" + io.clairveil.core.encoding.Hex.encode(step.details.principal)
                } else {
                    Bech32.encode(s.profile.config.accountPrefix, step.details.principal)
                }
                appendLine("Principal: $principal")
            }
            appendLine("Inputs: ${step.details.inputCount}")
            step.details.payments.forEachIndexed { i, p ->
                appendLine("Output $i: ${p.amount} ${s.asset.value}\n${p.address.encoded}")
                val disclosure = step.outputDisclosure(i)
                appendLine("Disclosure: ${disclosure.mode} / ${disclosure.policy}")
                if (disclosure.targetPubKey.isNotEmpty()) appendLine("Disclosure key: ${io.clairveil.core.encoding.Hex.encode(disclosure.targetPubKey)}")
                if (step.hasSelfViewDisclosure(i)) appendLine("Self-view enabled")
            }
            appendLine("Expires: ${step.expiresAtUnix}")
            append("Payload: ${step.payloadHash}")
        }
        val response = CompletableDeferred<Boolean>()
        answer = response
        mutate { it.copy(approval = StepApproval(step.operationId, "Approve ${step.action}", summary), phase = "Awaiting signature") }
        return try { response.await() } finally { answer = null; mutate { it.copy(approval = null) } }
    }
    fun approve(id: String, approved: Boolean) { if (mutable.value.approval?.id == id) answer?.complete(approved) }
    fun cancel() { answer?.complete(false) ?: job?.cancel() }
    fun inspectDisclosure(hash: String, keyHex: String?, useCurrent: Boolean, selfView: Boolean, result: (String) -> Unit) = launchWork("Verifying disclosure") {
        val s = session()
        val owned = keyHex?.takeIf { it.isNotBlank() }?.let { SecretBytes32.fromHex(it.trim()) }
        try {
            val text = withContext(Dispatchers.IO) { DisclosureInspector.inspect(s, hash.trim(), if (useCurrent) s.account.material.disclosureKey else owned, selfView) }
            result(text)
        } finally { owned?.close() }
        mutate { it.copy(phase = "Ready") }
    }
    fun clearMessage() { mutate { it.copy(message = null) } }
    private fun launchWork(phase: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            mutate { it.copy(busy = true, phase = phase, message = null) }
            try { block() } catch (error: Exception) {
                val message = if (error is CancellationException) "Cancelled; reconcile any broadcast attempt" else error.message?.take(512) ?: error.javaClass.simpleName
                log("status=failed\nreason=$message")
                mutate { it.copy(phase = "Needs attention", message = message, approval = null, connected = false, proverReady = false, shielded = null, transparent = null) }
                if (error is CancellationException) throw error
            } finally { answer = null; mutate { it.copy(busy = false, approval = null) } }
        }
    }
    private fun session(): SampleSession = requireNotNull(mutable.value.session) { "Import a development profile first" }
    private fun mutate(block: (SampleState) -> SampleState) { mutable.update(block) }
    private fun log(message: String) { mutate { it.copy(log = (it.log + "\n\n" + message).takeLast(20000)) } }
    override fun onCleared() {
        val cleanup = { mutable.value.session?.close(); database.close() }
        val active = job
        if (active != null && !active.isCompleted) active.invokeOnCompletion { cleanup() } else cleanup()
    }
}
