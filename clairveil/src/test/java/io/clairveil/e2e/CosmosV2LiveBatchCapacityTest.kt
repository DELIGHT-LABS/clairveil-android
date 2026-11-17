package io.clairveil.e2e

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.wallet.ClairveilTransactionAction
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CosmosV2LiveBatchCapacityTest {
    @Test(timeout = 900000)
    fun allSixteenInputsAndThirtyTwoOutputsExecuteAsOneBatchTransaction(): Unit = runBlocking {
        CosmosV2LiveEnvironment().use { env ->
            val signer = env.signer("alice")
            val client = env.client(signer)
            val alice = env.material("alice")
            val bob = env.material("bob")
            val asset = AssetId("uclair")
            val notes = InMemoryClairveilNoteStore()
            val reservations = InMemoryClairveilNoteReservationStore()
            val wallet = client.wallet(env.trust, alice, env.storage("alice", notes, reservations), env.proving)
            val bobWallet = env.client(env.signer("bob")).wallet(env.trust, bob, env.storage("bob", InMemoryClairveilNoteStore(), InMemoryClairveilNoteReservationStore()), env.proving)
            fun expires(): Long = System.currentTimeMillis() / 1000 + 1800
            val initialBalance = env.balance("alice")
            val transactions = JSONArray()
            val deposit = wallet.prepareDeposit(asset, BaseUnits.of(32), expires()).submit()
            transactions.put(JSONObject().put("action", "DEPOSIT").put("tx_hash", deposit.txHash))
            wallet.synchronize()
            assertThrows(Exception::class.java) {
                runBlocking { wallet.prepareBatchTransfer(List(32) { TransferRecipient(bob.shieldedAddress, asset, BaseUnits.ZERO) }, expires()) }
            }
            assertTrue(reservations.listReservations().isEmpty())
            val split = wallet.prepareBatchTransfer(List(16) { TransferRecipient(alice.shieldedAddress, asset, BaseUnits.of(2)) }, expires())
            assertEquals(1, split.details.inputCount)
            assertEquals(16, split.details.payments.size)
            val splitTx = split.submit()
            transactions.put(JSONObject().put("action", "BATCH_1X16").put("tx_hash", splitTx.txHash))
            wallet.synchronize()
            assertEquals(16, wallet.inventory(asset).available.size)

            val full = wallet.prepareBatchTransfer(List(32) { TransferRecipient(bob.shieldedAddress, asset, BaseUnits.of(1)) }, expires())
            assertEquals(ClairveilTransactionAction.BATCH_TRANSFER, full.action)
            assertEquals(16, full.details.inputCount)
            assertEquals(32, full.details.payments.size)
            val result = full.submit()
            val receipt = env.receipt(result.txHash)
            assertEquals(0, receipt.getInt("code"))
            transactions.put(JSONObject().put("action", "BATCH_16X32").put("tx_hash", result.txHash).put("gas_used", receipt.getString("gas_used")))
            env.results.resolve("transactions.json").writeText(transactions.toString(2))
            wallet.synchronize()
            bobWallet.synchronize()
            assertEquals(BaseUnits.ZERO, wallet.refreshBalance(asset).available)
            assertEquals(BaseUnits.of(32), bobWallet.refreshBalance(asset).available)
            assertEquals(32, bobWallet.inventory(asset).available.size)
            assertEquals(3, signer.signatures)
            assertEquals(initialBalance - 32.toBigInteger() - 30000.toBigInteger(), env.balance("alice"))
            assertEquals(17, reservations.listReservations().size)
            assertTrue(reservations.listReservations().all { it.status == NoteReservationStatus.CONFIRMED_SPENT })
            println("E2E full batch confirmed 16 inputs/32 outputs, one transaction, gas=${receipt.getString("gas_used")}; tx=${result.txHash}")
        }
    }
}
