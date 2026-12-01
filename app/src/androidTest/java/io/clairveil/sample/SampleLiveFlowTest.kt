package io.clairveil.sample

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.sample.presentation.SampleState
import io.clairveil.sample.wallet.DisclosureInspector
import io.clairveil.sample.wallet.TransactionDraft
import io.clairveil.storage.NoteSpendState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SampleLiveFlowTest {
    private fun read(scenario: ActivityScenario<MainActivity>): SampleState = AtomicReference<SampleState>().also { ref -> scenario.onActivity { ref.set(it.model.state.value) } }.get()
    private fun await(scenario: ActivityScenario<MainActivity>, condition: (SampleState) -> Boolean): SampleState {
        val deadline = System.currentTimeMillis() + 600000
        while (System.currentTimeMillis() < deadline) {
            val state = read(scenario)
            if (!state.busy && state.phase == "Needs attention") error(state.log)
            if (condition(state)) return state
            Thread.sleep(150)
        }
        error("Sample app operation timed out: ${read(scenario).phase}")
    }
    private fun execute(scenario: ActivityScenario<MainActivity>, draft: TransactionDraft, approve: Boolean = true): SampleState {
        scenario.onActivity { it.model.start(draft) }
        val seen = mutableSetOf<String>()
        return await(scenario) { state ->
            state.approval?.let { if (seen.add(it.id)) onView(withText(if (approve) "Approve" else "Decline")).perform(click()) }
            !state.busy
        }
    }

    @Test fun marooDepositTransferAndRecipientNote() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("marooWallet") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val initial = await(scenario) { !it.busy && it.connected && it.proverReady }
            require(initial.session?.profile?.isMarooLocal == true) { "Requires the local Maroo wallet" }
            fun select(id: String): SampleState {
                scenario.onActivity { it.model.selectAccount(id) }
                return await(scenario) { !it.busy && it.connected && it.session?.account?.id == id }
            }
            val bobBefore = select("bob")
            val bobAddress = requireNotNull(bobBefore.session).account.material.shieldedAddress
            val previousBobCommitments = bobBefore.notes.map { it.commitment }.toSet()
            val alice = select("alice")
            val asset = requireNotNull(alice.session).asset
            val deposited = execute(
                scenario,
                TransactionDraft(
                    TransactionDraft.Mode.DEPOSIT, BaseUnits.of(10),
                    "", emptyList(), emptyList(), true, true, false, null
                )
            )
            assertEquals(requireNotNull(alice.available) + BigInteger.TEN, deposited.available)
            val payment = TransferRecipient(bobAddress, asset, BaseUnits.of(3))
            val transferred = execute(
                scenario,
                TransactionDraft(
                    TransactionDraft.Mode.TRANSFER, BaseUnits.of(3),
                    bobAddress.encoded, listOf(payment), listOf(TransferDisclosureOptions.allPrivate()), true, true, false, null
                )
            )
            assertEquals(requireNotNull(deposited.available) - BigInteger.valueOf(3), transferred.available)
            val tx = transferred.history.first { it.getString("action") == "TRANSFER" }
            assertEquals("confirmed", tx.getString("status"))
            assertTrue(tx.getString("hash").matches(Regex("0x[0-9a-fA-F]{64}")))
            val bob = select("bob")
            assertEquals(requireNotNull(bobBefore.available) + BigInteger.valueOf(3), bob.available)
            val received = bob.notes.single {
                it.commitment !in previousBobCommitments &&
                    it.state == NoteSpendState.VERIFIED_UNSPENT && it.note.amount == BaseUnits.of(3) &&
                    it.source?.height == tx.getLong("height")
            }
            println("Confirmed transfer ${tx.getString("hash")} at ${received.source?.height}, Bob received 3 aokrw")
        }
    }

    @Test fun actualWalletScreensAndDurableStoresExecuteEveryCosmosFlow() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")
        var scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            var state = await(scenario) { !it.busy && it.session != null && it.connected }
            val profile = state.session!!.profile
            require(profile.config.chainId.startsWith("android-v2-e2e-") && listOf(profile.config.restEndpoint, profile.prover).all { java.net.URI(it).host == "127.0.0.1" }) { "Live instrumentation only spends on the disposable loopback chain" }
            val aliceId = "alice"
            scenario.onActivity { it.model.selectAccount(aliceId) }
            state = await(scenario) { !it.busy && it.session?.account?.id == aliceId && it.connected }
            val session = state.session!!
            val bob = session.accounts.first { it.id != session.account.id && it.id != "relayer" }
            val relayer = session.accounts.single { it.id == "relayer" }
            val aStart = state.available!!
            fun draft(mode: TransactionDraft.Mode, amount: Long = 0, recipient: String = session.account.address, payments: List<TransferRecipient> = emptyList(), disclosures: List<TransferDisclosureOptions> = List(payments.size) { TransferDisclosureOptions.allPrivate() }, autoPlan: Boolean = true, autoSign: Boolean = false) = TransactionDraft(mode, BaseUnits.of(amount), recipient, payments, disclosures, true, autoPlan, autoSign, relayer.id)
            val userBefore = runBlocking { session.bank(session.account.address) }
            execute(scenario, draft(TransactionDraft.Mode.DEPOSIT, 120))
            assertEquals(aStart + 120.toBigInteger(), read(scenario).available)
            assertEquals(userBefore - 10120.toBigInteger(), runBlocking { session.bank(session.account.address) })
            val payment = TransferRecipient(bob.material.shieldedAddress, session.asset, BaseUnits.of(10))
            val beforeHelperHistory = read(scenario).history.size
            execute(scenario, draft(TransactionDraft.Mode.TRANSFER, payments = listOf(payment), autoPlan = false, autoSign = true))
            assertEquals(beforeHelperHistory + 1, read(scenario).history.size)
            if (read(scenario).history.first().getString("action") != "TRANSFER") execute(scenario, draft(TransactionDraft.Mode.TRANSFER, payments = listOf(payment)))
            val batchPayments = listOf(7L, 8L).map { TransferRecipient(bob.material.shieldedAddress, session.asset, BaseUnits.of(it)) }
            val disclosure = listOf(TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_FROM_TO), TransferDisclosureOptions.recipientEncrypted(TransferDisclosurePolicy.AMOUNT_FROM_TO, bob.material.disclosurePublicKey!!.compressed.toByteArray()))
            state = execute(scenario, draft(TransactionDraft.Mode.BATCH, payments = batchPayments, disclosures = disclosure, autoSign = true))
            val batchHash = state.history.first { it.getString("action") == "BATCH_TRANSFER" }.getString("hash")
            val decoded = runBlocking { DisclosureInspector.inspect(session, batchHash, bob.material.disclosureKey, false) }
            assertTrue(decoded.contains("Digest and commitment verified"))
            assertTrue(runBlocking { DisclosureInspector.inspect(session, batchHash, session.account.material.disclosureKey, true) }.contains("Output"))
            execute(scenario, draft(TransactionDraft.Mode.WITHDRAW, 20))
            val relayBefore = runBlocking { session.bank(relayer.address) }
            state = execute(scenario, draft(TransactionDraft.Mode.RELAY_WITHDRAW, 15))
            val relayRow = state.history.first { it.getString("action") == "WITHDRAW" && it.getString("payer") == relayer.id }
            assertEquals("confirmed", relayRow.getString("status"))
            assertEquals(relayBefore - 10000.toBigInteger(), runBlocking { session.bank(relayer.address) })
            assertTrue(state.notes.any { it.state == NoteSpendState.SPENT })
            val beforeDecline = runBlocking { session.bank(session.account.address) }
            val balanceBeforeDecline = state.available
            execute(scenario, draft(TransactionDraft.Mode.WITHDRAW, 1), approve = false)
            assertEquals(beforeDecline, runBlocking { session.bank(session.account.address) })
            assertEquals(balanceBeforeDecline, read(scenario).available)

            scenario.onActivity { it.model.selectAccount(bob.id) }
            state = await(scenario) { !it.busy && it.session?.account?.id == bob.id && it.connected }
            val bobSession = state.session!!
            val bobAmount = requireNotNull(state.available)
            require(bobAmount > BigInteger.ONE)
            val priorOperations = state.history.mapTo(HashSet()) { it.getString("id") }
            val toAlice = TransferRecipient(bobSession.accounts.first { it.id == aliceId }.material.shieldedAddress, bobSession.asset, BaseUnits(bobAmount - BigInteger.ONE))
            execute(scenario, draft(TransactionDraft.Mode.TRANSFER, payments = listOf(toAlice)))
            assertTrue(read(scenario).history.any { it.getString("id") !in priorOperations && it.getString("owner") == bob.id && it.getString("action") == "MERGE_NOTES" })
            execute(scenario, draft(TransactionDraft.Mode.WITHDRAW, 1, recipient = bobSession.account.address))
            assertEquals(BigInteger.ZERO, read(scenario).available)
            execute(scenario, draft(TransactionDraft.Mode.DEPOSIT, 32))
            execute(scenario, draft(TransactionDraft.Mode.BATCH, payments = List(16) { TransferRecipient(bobSession.account.material.shieldedAddress, bobSession.asset, BaseUnits.of(2)) }, autoSign = true))
            assertEquals(16, read(scenario).notes.count { it.state == NoteSpendState.VERIFIED_UNSPENT && it.note.amount == BaseUnits.of(2) })
            assertEquals(BigInteger.valueOf(32), read(scenario).available)
            execute(scenario, draft(TransactionDraft.Mode.BATCH, payments = List(32) { TransferRecipient(toAlice.address, bobSession.asset, BaseUnits.of(1)) }))
            assertEquals(BigInteger.ZERO, read(scenario).available)

            scenario.onActivity { it.model.selectAccount(aliceId) }
            state = await(scenario) { !it.busy && it.session?.account?.id == aliceId && it.connected }
            val persistedBalance = state.available
            val persistedAddress = state.session!!.account.material.shieldedAddress.encoded
            scenario.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            state = await(scenario) { !it.busy && it.session != null && it.connected }
            assertEquals(persistedAddress, state.session!!.account.material.shieldedAddress.encoded)
            assertEquals(persistedBalance, state.available)
            assertTrue(state.history.isNotEmpty())
            assertTrue(state.notes.any { it.state == NoteSpendState.SPENT })
            println("Sample Android E2E confirmed deposit/scan/transfer/batch16x32/withdraw/relay/merge/decline/reopen; available=$persistedBalance")
        } finally { scenario.close() }
    }
}
