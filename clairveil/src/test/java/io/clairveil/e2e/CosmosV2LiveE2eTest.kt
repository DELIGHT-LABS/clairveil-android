package io.clairveil.e2e

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.cosmos.transaction.v2.CosmosV2Submitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.HttpAuditFieldProver
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.wallet.ClairveilPreparedTransaction
import io.clairveil.wallet.ClairveilTransactionAction
import io.clairveil.wallet.ClairveilWallet
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/** Runs the same wallet lifecycle against a disposable chain with the selected prover. */
class CosmosV2LiveE2eTest {
    @Test(timeout = 1800000)
    fun completeCosmosV2WalletLifecycle(): Unit = runBlocking {
        CosmosV2LiveEnvironment().use { env ->
            val asset = AssetId("uclair")
            val fee = BigInteger.valueOf(10000)
            val aliceSigner = env.signer("alice")
            val bobSigner = env.signer("bob")
            val relaySigner = env.signer("relayer")
            val alice = env.material("alice")
            val bob = env.material("bob")
            val client = env.client(aliceSigner)
            val aliceNotes = InMemoryClairveilNoteStore()
            val aliceReservations = InMemoryClairveilNoteReservationStore()
            val aliceStorage = env.storage("alice", aliceNotes, aliceReservations)
            val bobNotes = InMemoryClairveilNoteStore()
            val bobReservations = InMemoryClairveilNoteReservationStore()
            val bobStorage = env.storage("bob", bobNotes, bobReservations)
            var wallet = client.wallet(env.trust, alice, aliceStorage, env.proving)
            val bobWallet = env.client(bobSigner).wallet(env.trust, bob, bobStorage, env.proving)
            val report = JSONArray()
            val initialReserve = client.queries.getReserve("uclair").moduleBalance.toBigInteger()
            fun expires(): Long = System.currentTimeMillis() / 1000 + 1800
            suspend fun record(action: String, hash: String, height: Long) {
                val receipt = env.receipt(hash)
                assertEquals(receipt.toString(), 0, receipt.getInt("code"))
                assertTrue(receipt.getString("gas_used").toLong() > 0)
                report.put(JSONObject().put("action", action).put("tx_hash", hash).put("height", height).put("gas_used", receipt.getString("gas_used")))
                env.results.resolve("transactions.json").writeText(report.toString(2))
                println("E2E confirmed action=$action height=$height tx=$hash")
            }
            suspend fun sync(target: ClairveilWallet) {
                repeat(100) { if (!target.synchronize(maxPages = 1).hasMore) return }
                error("Scan did not finish within page budget")
            }
            val aliceHome = io.clairveil.wallet.ClairveilWalletReader.open(env.rest, env.trust, alice, aliceNotes, env.proving.cryptography, aliceStorage.reservationIndex)
            suspend fun assertBalances(a: Long, b: Long) {
                assertEquals(BaseUnits.of(a), aliceHome.refreshBalance(asset, maxPages = 100).available)
                assertEquals(BaseUnits.of(b), bobWallet.refreshBalance(asset, maxPages = 100).available)
            }
            suspend fun submit(step: ClairveilPreparedTransaction, owner: String = "alice") {
                val before = env.balance(owner)
                val deposit = step.details.publicAmount?.toBaseUnits()?.value.takeIf { step.action == ClairveilTransactionAction.DEPOSIT || step.action == ClairveilTransactionAction.CREATE_ZERO_NOTE } ?: BigInteger.ZERO
                val inputs = step.proof.intent.nullifiers
                val result = step.use { it.submit() }
                record(step.action.name, result.txHash, requireNotNull(result.heightOrBlock))
                assertEquals(before - fee - deposit, env.balance(owner))
                assertThrows(Exception::class.java) { runBlocking { step.submit() } }
                sync(if (owner == "alice") wallet else bobWallet)
                if (inputs.isNotEmpty()) {
                    val evidence = client.queries.checkNullifiers(inputs)
                    assertEquals(inputs.toSet(), evidence.map { it.nullifier }.toSet())
                    assertEquals(inputs.size, evidence.size)
                    assertTrue(evidence.all { it.used })
                    val store = if (owner == "alice") aliceNotes else bobNotes
                    val consumed = store.listTracked().filter { it.nullifier in inputs }
                    assertEquals(inputs.size, consumed.size)
                    assertTrue(consumed.all { it.state == NoteSpendState.SPENT })
                }
            }
            (env.prover as? HttpAuditFieldProver)?.let { assertTrue(it.readiness().isReady) }
            wallet.runtime()
            assertBalances(0, 0)

            submit(wallet.prepareDeposit(asset, BaseUnits.of(120), expires()))
            assertBalances(120, 0)
            val afterDeposit = requireNotNull(aliceNotes.readPrivacyScanCheckpoint(env.config.chainId).cursor)
            wallet = client.wallet(env.trust, alice, aliceStorage, env.proving)
            sync(wallet)
            assertEquals(afterDeposit, aliceNotes.readPrivacyScanCheckpoint(env.config.chainId).cursor)
            assertEquals(BaseUnits.of(120), wallet.refreshBalance(asset).available)

            var transferDone = false
            repeat(8) {
                if (!transferDone) {
                    val step = wallet.prepareTransferStep(TransferRecipient(bob.shieldedAddress, asset, BaseUnits.of(30)), expires())
                    assertFalse(step.canRelay)
                    transferDone = step.action == ClairveilTransactionAction.TRANSFER
                    submit(step)
                    if (!transferDone) assertEquals(ClairveilTransactionAction.CREATE_ZERO_NOTE, step.action)
                }
            }
            assertTrue(transferDone)
            assertBalances(90, 30)

            val batch = wallet.prepareBatchTransfer(
                listOf(TransferRecipient(bob.shieldedAddress, asset, BaseUnits.of(7)), TransferRecipient(bob.shieldedAddress, asset, BaseUnits.of(8))),
                expires(),
                listOf(
                    TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_FROM_TO),
                    TransferDisclosureOptions.recipientEncrypted(TransferDisclosurePolicy.AMOUNT_FROM_TO, requireNotNull(bob.disclosurePublicKey).compressed.toByteArray())
                )
            )
            assertEquals(ClairveilTransactionAction.BATCH_TRANSFER, batch.action)
            assertEquals(3, batch.details.payments.size)
            submit(batch)
            assertBalances(75, 45)
            CosmosV2LiveScanChecks.verifyDisclosures(env, client.queries, alice, bob, batch.proof.intent.outputs.map { it.commitment })

            var directDone = false
            repeat(8) {
                if (!directDone) {
                    val step = wallet.prepareWithdrawStep(asset, BaseUnits.of(20), env.address("direct_recipient"), expires())
                    assertFalse(step.canRelay)
                    val recipientBefore = env.balance("direct_recipient")
                    directDone = step.action == ClairveilTransactionAction.WITHDRAW
                    submit(step)
                    assertEquals(recipientBefore + if (directDone) BigInteger.valueOf(20) else BigInteger.ZERO, env.balance("direct_recipient"))
                }
            }
            assertTrue(directDone)
            assertBalances(55, 45)

            var relayDone = false
            repeat(8) {
                if (!relayDone) {
                    val step = wallet.prepareWithdrawStep(asset, BaseUnits.of(15), env.address("relay_recipient"), expires(), relayed = true)
                    if (!step.canRelay) {
                        val relayBefore = env.balance("relayer")
                        submit(step)
                        assertEquals(relayBefore, env.balance("relayer"))
                    } else {
                        assertEquals(ClairveilTransactionAction.WITHDRAW, step.action)
                        val userBefore = env.balance("alice")
                        val payerBefore = env.balance("relayer")
                        assertEquals(BigInteger.ZERO, env.balance("relay_recipient"))
                        val exported = step.handoff()
                        val relayClient = env.client(relaySigner)
                        val runtime = ClairveilV2RuntimeLoader(relayClient.queries, env.trust)
                        val submitter = CosmosV2Submitter(env.config, relayClient.queries, relaySigner, AuditProofSnapshotSource { env.proving.artifacts.snapshot(runtime.load()) })
                        val result = submitter.submit(exported, env.observer("relayer", step.operationId))
                        record("RELAY_WITHDRAW", result.txHash, requireNotNull(result.heightOrBlock))
                        val message = env.get("/cosmos/tx/v1beta1/txs/${result.txHash}").getJSONObject("tx").getJSONObject("body").getJSONArray("messages").getJSONObject(0)
                        assertEquals("/clairveil.privacy.v2.MsgWithdraw", message.getString("@type"))
                        assertEquals(env.address("relayer"), message.getString("creator"))
                        assertEquals(env.address("relay_recipient"), message.getString("recipient"))
                        assertEquals(userBefore, env.balance("alice"))
                        assertEquals(payerBefore - fee, env.balance("relayer"))
                        assertEquals(BigInteger.valueOf(15), env.balance("relay_recipient"))
                        assertThrows(Exception::class.java) { runBlocking { step.submit() } }
                        assertThrows(Exception::class.java) { runBlocking { submitter.submit(exported, env.observer("replay", step.operationId)) } }
                        relayDone = true
                    }
                }
            }
            assertTrue(relayDone)
            assertBalances(40, 45)
            assertTrue(aliceReservations.listReservations().all { it.status == NoteReservationStatus.CONFIRMED_SPENT })

            var merged = false
            var bobTransferDone = false
            repeat(8) {
                if (!bobTransferDone) {
                    val step = bobWallet.prepareTransferStep(TransferRecipient(alice.shieldedAddress, asset, BaseUnits.of(44)), expires())
                    assertFalse(step.canRelay)
                    merged = merged || step.action == ClairveilTransactionAction.MERGE_NOTES
                    bobTransferDone = step.action == ClairveilTransactionAction.TRANSFER
                    submit(step, "bob")
                }
            }
            assertTrue(merged && bobTransferDone)
            assertBalances(84, 1)
            assertTrue(bobReservations.listReservations().all { it.status == NoteReservationStatus.CONFIRMED_SPENT })
            val reserve = client.queries.getReserve("uclair")
            assertTrue(reserve.invariantHolds)
            assertEquals(initialReserve + BigInteger.valueOf(85), reserve.moduleBalance.toBigInteger())

            val restored = client.wallet(env.trust, alice, env.storage("rescan", InMemoryClairveilNoteStore(), InMemoryClairveilNoteReservationStore()), env.proving)
            sync(restored)
            assertEquals(BaseUnits.of(84), restored.refreshBalance(asset).available)
            assertTrue(restored.inventory(asset).tracked.any { it.state == NoteSpendState.SPENT })
            assertEquals(2, bobSigner.signatures)
            assertEquals(1, relaySigner.signatures)
            CosmosV2LiveScanChecks.verifySplitRestartAndRowReload(env, client.queries, alice, 84)
            println("E2E complete: real deposit/scan/transfer/batch/direct-withdraw/relay-withdraw; report=${env.results}")
        }
    }
}
