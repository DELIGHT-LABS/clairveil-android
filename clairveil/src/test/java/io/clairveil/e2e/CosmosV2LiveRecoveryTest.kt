package io.clairveil.e2e

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.cosmos.ClairveilCosmosClient
import io.clairveil.cosmos.query.ClairveilCosmosApi
import io.clairveil.cosmos.signing.CosmosClairveilSigner
import io.clairveil.cosmos.transaction.CosmosTxResult
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CosmosV2LiveRecoveryTest {
    @Test(timeout = 900000)
    fun lateApprovalAndLostBroadcastAcknowledgementRecoverFromActualChainEvidence(): Unit = runBlocking {
        CosmosV2LiveEnvironment().use { env ->
            val asset = AssetId("uclair")
            val signer = env.signer("alice")
            val material = env.material("alice")
            val notes = InMemoryClairveilNoteStore()
            val reservations = InMemoryClairveilNoteReservationStore()
            val storage = env.storage("alice", notes, reservations)
            val client = env.client(signer)
            val wallet = client.wallet(env.trust, material, storage, env.proving)
            fun expires(): Long = System.currentTimeMillis() / 1000 + 1800
            val deposit = wallet.prepareDeposit(asset, BaseUnits.of(25), expires()).submit()
            assertEquals(0, env.receipt(deposit.txHash).getInt("code"))
            assertEquals(BaseUnits.of(25), wallet.refreshBalance(asset, maxPages = 100).available)

            var deadline = 0L
            val slowSigner = object : CosmosClairveilSigner by signer {
                override suspend fun signDirect(signDocBytes: ByteArray): ByteArray {
                    val signed = signer.signDirect(signDocBytes)
                    delay(maxOf(0, deadline * 1000 - System.currentTimeMillis() + 1200))
                    return signed
                }
            }
            val delayed = ClairveilCosmosClient(env.config, slowSigner).wallet(env.trust, material, storage, env.proving)
            deadline = System.currentTimeMillis() / 1000 + 15
            val stale = delayed.prepareWithdrawStep(asset, BaseUnits.of(25), env.address("direct_recipient"), deadline)
            assertEquals(BaseUnits.ZERO, wallet.refreshBalance(asset).available)
            assertThrows(Exception::class.java) { runBlocking { wallet.prepareWithdrawStep(asset, BaseUnits.of(25), env.address("direct_recipient"), expires()) } }
            val beforeExpiry = env.balance("alice")
            assertThrows(Exception::class.java) { runBlocking { stale.submit() } }
            assertEquals(beforeExpiry, env.balance("alice"))
            assertTrue(reservations.listReservations().all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
            assertEquals(BaseUnits.of(25), wallet.refreshBalance(asset).available)

            var sends = 0
            var committedHash = ""
            val lostAcknowledgement = object : ClairveilCosmosApi by client.queries {
                override suspend fun broadcastTx(txRaw: ByteArray, onAccepted: suspend (String) -> Unit): CosmosTxResult {
                    sends++
                    val actual = client.queries.broadcastTx(txRaw) { hash -> committedHash = hash }
                    check(actual.code == 0 && actual.height != null)
                    throw IOException("Test-only lost acknowledgement after real chain execution")
                }
            }
            val ambiguous = ClairveilCosmosClient(env.config, signer, lostAcknowledgement).wallet(env.trust, material, storage, env.proving)
            val bob = env.material("bob")
            val batch = ambiguous.prepareBatchTransfer(listOf(TransferRecipient(bob.shieldedAddress, asset, BaseUnits.of(7))), expires())
            val checkpoint = notes.readPrivacyScanCheckpoint(env.config.chainId)
            val beforeSend = env.balance("alice")
            assertThrows(IOException::class.java) { runBlocking { batch.submit() } }
            assertEquals(1, sends)
            assertEquals(beforeSend - 10000.toBigInteger(), env.balance("alice"))
            assertEquals(0, env.receipt(committedHash).getInt("code"))
            assertEquals(checkpoint, notes.readPrivacyScanCheckpoint(env.config.chainId))
            assertEquals(1, notes.listTracked().size)
            assertEquals(NoteSpendState.VERIFIED_UNSPENT, notes.listTracked().single().state)
            val blocked = reservations.listReservations().filter { it.operationId == batch.operationId }
            assertEquals(1, blocked.size)
            assertTrue(blocked.all { it.status == NoteReservationStatus.UNKNOWN })
            assertThrows(Exception::class.java) { runBlocking { batch.submit() } }
            assertThrows(Exception::class.java) { runBlocking { batch.discard() } }

            val reopened = client.wallet(env.trust, material, storage, env.proving)
            assertEquals(BaseUnits.of(18), reopened.refreshBalance(asset).available)
            assertTrue(notes.listTracked().any { it.state == NoteSpendState.SPENT && it.note.amount == BaseUnits.of(25) })
            val reconciled = reservations.listReservations().filter { it.operationId == batch.operationId }
            assertEquals(1, reconciled.size)
            assertTrue(reconciled.all { it.status == NoteReservationStatus.CONFIRMED_SPENT })
            assertEquals(1, sends)
            println("E2E recovery confirmed expiry-before-broadcast, reservation exclusion, lost-ack recovery and no retry; tx=$committedHash")
        }
    }
}
