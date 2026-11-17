package io.clairveil.wallet

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.support.RealWalletFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WalletProofPreparerTest {
    @Test
    fun allFourPublicOperationsReachTheBundledVerifierUsingActualTaggedProofs(): Unit = runBlocking {
        for (kind in AuditKind.entries) RealWalletFixture.create(kind).use { f ->
            val store = InMemoryClairveilNoteReservationStore()
            val storage = ClairveilStorage(InMemoryClairveilNoteStore(), store, ByteArray(32) { 1 }) { PrivacySubmissionObserver.untracked }
            val preparer = WalletProofPreparer(
                f.material,
                f.api,
                storage,
                f.proving,
                f.real.snapshots,
                ClairveilNoteReservationManager("test", ByteArray(32) { 1 }, store),
                ClairveilV2Submitter { _, _ -> TxResult("unused") },
                { 100 }
            )
            val op = preparer.prepare(f.prepared.snapshot, kind, ClairveilTransactionAction.valueOf(kind.name), f.inputs, f.outputs, f.prepared.intent.expiresAtUnix, f.prepared.intent.principal, selfView = false)
            assertArrayEquals(f.real.vectors.proof(f.c), op.proof.proof)
            assertEquals(kind, op.proof.intent.kind)
            assertEquals(1, f.requests)
            op.discard()
            assertThrows(Exception::class.java) { runBlocking { op.submit() } }
            storage.close()
        }
    }
}
