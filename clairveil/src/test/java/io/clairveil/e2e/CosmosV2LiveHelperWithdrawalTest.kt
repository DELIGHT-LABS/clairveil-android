package io.clairveil.e2e

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.note.v2.V2NoteRecovery
import io.clairveil.cosmos.ClairveilCosmosClient
import io.clairveil.cosmos.query.HttpClairveilCosmosApi
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.OnDeviceAuditFieldProver
import io.clairveil.query.rest.JavaNetPrivacyHttpTransport
import io.clairveil.query.rest.PrivacyHttpTransport
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.wallet.ClairveilPreparedTransaction
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.ClairveilReservationIndex
import io.clairveil.wallet.ClairveilStorage
import io.clairveil.wallet.ClairveilTransactionAction
import io.clairveil.wallet.ClairveilWallet
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Collections

class CosmosV2LiveHelperWithdrawalTest {
    @Test(timeout = 240000)
    fun threeSingleNotesRequireTwoConfirmedHelpersBeforeNativeWithdrawal(): Unit = runBlocking {
        CosmosV2LiveEnvironment().use { env ->
            assumeTrue(env.prover is OnDeviceAuditFieldProver)
            val signer = env.signer("alice")
            val wallet = env.client(signer).wallet(env.trust, env.material("alice"), env.storage("alice", InMemoryClairveilNoteStore(), InMemoryClairveilNoteReservationStore()), env.proving)
            val asset = AssetId("uclair")
            val recipient = env.address("three_note_recipient")
            val recipientBefore = env.balance("three_note_recipient")
            fun expiry() = System.currentTimeMillis() / 1000 + 1800
            suspend fun ClairveilWallet.withdrawThree() = prepareWithdrawStep(asset, BaseUnits.of(3), recipient, expiry())
            repeat(3) { wallet.prepareDeposit(asset, BaseUnits.of(1), expiry()).use { it.submit() } }
            assertEquals(BaseUnits.of(3), wallet.refreshBalance(asset).available)
            val before = signer.signatures
            var step = wallet.withdrawThree()
            for (expected in listOf(ClairveilTransactionAction.MERGE_NOTES, ClairveilTransactionAction.PREPARE_WITHDRAW)) {
                assertEquals(expected, step.action)
                val confirmed = step
                confirmed.use { it.submit() }
                step = withTimeout(60000) {
                    var next: ClairveilPreparedTransaction? = null
                    while (next == null) {
                        next = wallet.prepareAfterHelper(confirmed) { withdrawThree() }
                        if (next == null) delay(200)
                    }
                    next
                }
            }
            assertEquals(ClairveilTransactionAction.WITHDRAW, step.action)
            val result = step.use { it.submit() }
            assertEquals(0, env.receipt(result.txHash).getInt("code"))
            assertEquals(before + 3, signer.signatures)
            assertEquals(BaseUnits.of(0), wallet.refreshBalance(asset).available)
            assertEquals(recipientBefore + 3.toBigInteger(), env.balance("three_note_recipient"))
        }
    }

    @Test(timeout = 600000)
    fun prepare500FromConfirmedOutputsWithoutAHostScanOrFinalSignature(): Unit = runBlocking {
        CosmosV2LiveEnvironment().use { env ->
            val zero = ClairveilTransactionAction.CREATE_ZERO_NOTE
            val merge = ClairveilTransactionAction.MERGE_NOTES
            val split = ClairveilTransactionAction.PREPARE_WITHDRAW
            val scenarios = listOf(Triple("alice", listOf(750L), listOf(zero, split)), Triple("bob", List(4) { 140L }, listOf(merge, merge, split)))
            for ((role, deposits, helpers) in scenarios) {
                val signer = env.signer(role)
                val traffic = PrivacyTraffic()
                val proving = ClairveilProving(
                    AuditFieldProver { request ->
                        traffic.calls += PrivacyTraffic.Call("prover_request")
                        env.proving.prover.prove(request).also { traffic.calls += PrivacyTraffic.Call("prover_response") }
                    },
                    env.proving.artifacts,
                    env.proving.cryptography
                )
                val client = ClairveilCosmosClient(env.config, signer, HttpClairveilCosmosApi(env.config, transport = traffic))
                val material = env.material(role)
                var acceptedNs = 0L
                val index = ClairveilReservationIndex(InMemoryClairveilNoteReservationStore(), ByteArray(32) { 8 })
                val storage = ClairveilStorage(InMemoryClairveilNoteStore(), index) { intent ->
                    val journal = env.observer(role, intent.operationId, intent)
                    object : PrivacySubmissionObserver by journal {
                        override suspend fun accepted(txHash: String) { journal.accepted(txHash); acceptedNs = System.nanoTime() }
                    }
                }
                storage.use {
                    val wallet = client.wallet(env.trust, material, storage, proving)
                    val asset = AssetId("uclair")
                    val recipient = env.address("helper_recipient")
                    fun expiry() = System.currentTimeMillis() / 1000 + 1800
                    suspend fun ClairveilWallet.prepare500() = prepareWithdrawStep(asset, BaseUnits.of(500), recipient, expiry())
                    for (deposit in deposits) wallet.prepareDeposit(asset, BaseUnits.of(deposit), expiry()).use { it.submit() }
                    assertEquals(BaseUnits.of(deposits.sum()), wallet.refreshBalance(asset).available)
                    var step = wallet.prepare500()
                    for (action in helpers) {
                        assertEquals(action, step.action)
                        val previous = step
                        acceptedNs = 0
                        previous.use { it.submit() }
                        val receiptNs = System.nanoTime()
                        check(acceptedNs > 0)
                        val signatures = signer.signatures
                        val effects = requireNotNull(previous.helperEffects)
                        traffic.calls.clear()
                        var projectionNs = 0L
                        var attempts = 0
                        step = withTimeout(60000) {
                            var next: ClairveilPreparedTransaction? = null
                            while (next == null) {
                                attempts++
                                next = wallet.prepareAfterHelper(previous) {
                                    projectionNs = System.nanoTime()
                                    traffic.calls += PrivacyTraffic.Call("projection_ready")
                                    prepare500()
                                }
                                if (next == null) delay(200)
                            }
                            next
                        }
                        val proofNs = System.nanoTime()
                        assertEquals(signatures, signer.signatures)
                        val kind = if (effects.inputs.isEmpty()) V2EnvelopeKind.DEPOSIT_NOTE else V2EnvelopeKind.TRANSFER_NOTE
                        val recovered = effects.recoveryOutputs.mapIndexed { i, output ->
                            val recovery = V2NoteRecovery(V2EncryptedEnvelope.decode(output.ciphertext, kind), output.viewTag)
                            requireNotNull(V2NoteCipher().recover(recovery, material, output.commitment, i, asset)).verifiedIdentity().nullifier.toHex()
                        }
                        val selected = step.proof.intent.nullifiers.map { it.toHex() }.toSet()
                        val scopes = setOf(effects.inputs.map { it.toHex() }.toSet(), recovered.toSet(), selected)
                        assertTrue("Follow-up proof must spend the receipt's primary output", recovered.first() in selected)
                        val calls = synchronized(traffic.calls) { traffic.calls.toList() }
                        fun phase(name: String): Int {
                            assertEquals("$action phase $name", 1, calls.count { it.route == name })
                            return calls.indexOfFirst { it.route == name }
                        }
                        fun selectedBatch(call: PrivacyTraffic.Call) = call.route == "nullifiers" && call.ids == selected
                        val projection = phase("projection_ready")
                        val sent = phase("prover_request")
                        val received = phase("prover_response")
                        assertTrue("$action phases must be ordered", projection < sent && sent < received)
                        val discovery = calls.count { it.route == "privacy_scan" }
                        val nullifierBatches = calls.filter { it.route == "nullifiers" }
                        val unscoped = nullifierBatches.count { it.ids !in scopes }
                        assertEquals("$action hot path privacy scans", 0, discovery)
                        assertEquals("$action hot path batches outside the helper/output/selected scopes", 0, unscoped)
                        assertTrue(
                            "$action should check selected inputs at reservation and before disclosure",
                            calls.subList(projection + 1, sent).count(::selectedBatch) >= 2
                        )
                        assertEquals(
                            "$action should recheck selected inputs after the prover replies",
                            1,
                            calls.drop(received + 1).count(::selectedBatch)
                        )
                        println("local-helper $action -> ${step.action}: accepted_to_receipt_ms=${(receiptNs - acceptedNs) / 1_000_000} receipt_to_projection_ms=${(projectionNs - receiptNs) / 1_000_000} projection_to_proof_ms=${(proofNs - projectionNs) / 1_000_000} projection_attempts=$attempts scans=$discovery unscoped_nullifier_batches=$unscoped bounded_nullifier_batches=${nullifierBatches.size}")
                    }
                    assertEquals(ClairveilTransactionAction.WITHDRAW, step.action)
                    assertEquals(BaseUnits.of(500), requireNotNull(step.details.publicAmount).toBaseUnits())
                    assertEquals(deposits.size + helpers.size, signer.signatures)
                    step.discard()
                }
            }
        }
    }

    private class PrivacyTraffic(private val transport: PrivacyHttpTransport = JavaNetPrivacyHttpTransport()) : PrivacyHttpTransport by transport {
        data class Call(val route: String, val ids: Set<String> = emptySet())
        val calls = Collections.synchronizedList(mutableListOf<Call>())

        override suspend fun postJson(url: String, body: String, timeoutMillis: Long): String {
            record(url, body)
            return transport.postJson(url, body, timeoutMillis)
        }

        override suspend fun postJsonAtHeight(url: String, body: String, height: Long, timeoutMillis: Long): String {
            record(url, body)
            return transport.postJsonAtHeight(url, body, height, timeoutMillis)
        }

        private fun record(url: String, body: String) {
            when (url.substringAfterLast('/')) {
                "privacy_scan" -> calls += Call("privacy_scan")
                "nullifiers" -> {
                    val array = JSONObject(body).getJSONArray("nullifiers")
                    calls += Call("nullifiers", List(array.length()) { array.getString(it) }.toSet())
                }
            }
        }
    }
}
