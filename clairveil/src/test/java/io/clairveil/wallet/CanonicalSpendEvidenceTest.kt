package io.clairveil.wallet

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.types.Bytes32
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.runtime.PinnedRuntimeQueries
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.support.RealWalletFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CanonicalSpendEvidenceTest {
    @Test fun forkDuringFinalSelectedReadRejectsOrdinaryAndLegacyHelperProofs(): Unit = runBlocking {
        for (legacy in listOf(false, true)) RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            var selectedChecks = 0
            val wallet = h.withSelectedRead {
                if (++selectedChecks == 3) h.fork++
            }

            assertThrows(IllegalStateException::class.java) { runBlocking { h.prepare(wallet, legacy) } }

            assertEquals(3, selectedChecks)
            assertEquals(1, f.requests) // The fork happened after proof verification, not during planning.
            assertEquals(NoteReservationStatus.RELEASED, h.storage.manager(h.scope).store.listReservations().single().status)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun forkDuringPostApprovalReadStopsOrdinaryAndLegacyHelperBroadcasts(): Unit = runBlocking {
        for (legacy in listOf(false, true)) RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            var changeBlockOnNextRead = false
            val wallet = h.withSelectedRead {
                if (changeBlockOnNextRead) h.fork++
            }
            val step = h.prepare(wallet, legacy)
            h.beforeSend = { changeBlockOnNextRead = true }

            assertThrows(IllegalStateException::class.java) { runBlocking { step.submit() } }

            assertEquals(2, h.fork)
            val row = h.storage.manager(h.scope).store.listReservations().single()
            assertEquals(NoteReservationStatus.REPLAN_REQUIRED, row.status)
            assertEquals("true", row.metadata["no_broadcast_attempt"])
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun inventoryDoesNotReconcileSpentEvidenceFromAReplacedBlock(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = HelperWithdrawalFixture(f)
            h.seed()
            h.storage.manager(h.scope).prepareSpendableReservation(f.inputs, ClairveilNoteReservationManager.KIND_WITHDRAW)
            val wallet = h.forkAfterReading {
                h.fork++
            }
            h.r.spent += requireNotNull(h.primary.nullifier).toHex()

            val failure = assertThrows(ClairveilException::class.java) { runBlocking { wallet.inventory(h.asset) } }

            assertEquals(ClairveilErrorCode.INVALID_CURSOR, failure.code)
            assertEquals(NoteReservationStatus.PROVING, h.storage.manager(h.scope).store.listReservations().single().status)
        }
    }

    private suspend fun HelperWithdrawalFixture.prepare(wallet: ClairveilWallet, legacy: Boolean): ClairveilPreparedTransaction =
        if (legacy) {
            requireNotNull(wallet.prepareAfterHelper(effects, receipt.txHash, receipt) { prepare(this) })
        } else {
            prepare(wallet)
        }

    private fun HelperWithdrawalFixture.withSelectedRead(afterRead: () -> Unit): ClairveilWallet = forkAfterReading {
        if (it == listOf(primary.nullifier)) afterRead()
    }

    private fun HelperWithdrawalFixture.forkAfterReading(afterRead: (List<Bytes32>) -> Unit): ClairveilWallet {
        val queries = api
        return reopen(object : ClairveilPrivacyReadApi by queries, PinnedRuntimeQueries by (queries as PinnedRuntimeQueries) {
            override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> =
                queries.checkNullifiersAtHeight(nullifiers, stateHeight).also { afterRead(nullifiers) }
        })
    }
}
