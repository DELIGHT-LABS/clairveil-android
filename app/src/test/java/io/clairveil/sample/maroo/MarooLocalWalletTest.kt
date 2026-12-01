package io.clairveil.sample.maroo

import io.clairveil.core.ClairveilCore
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationRecord
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.sample.wallet.DevelopmentSigner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarooLocalWalletTest {
    private fun signer(n: Byte) = DevelopmentSigner(SecretBytes32.from(ByteArray(32).also { it[31] = n }))

    @Test fun revertedSpendReleasesTheWholeBatchOnlyAfterCurrentUnspentEvidence() = runBlocking {
        val hash = "0x" + "ab".repeat(32)
        val outcome = MarooReceiptOutcome(hash, 42, "failed_on_chain")
        fun input(n: Int, status: NoteReservationStatus) = NoteReservationRecord(
            reservationId = "r$n", operationId = "op", ownerKeyId = "alice", nullifierLookupKey = "key$n",
            nullifierLookupKeyId = "index", status = status, kind = "transfer", noteId = "nullifier:$n",
            amount = "3", txHash = "", height = 10, sequence = n.toLong(), submittedTxHash = hash
        )
        val records = listOf(input(1, NoteReservationStatus.SUBMITTED), input(2, NoteReservationStatus.UNKNOWN))
        val store = InMemoryClairveilNoteReservationStore.restore(records)
        val unspent = records.map { it.noteId }.toSet()
        assertFalse(releaseRevertedInputs(store, records, outcome, 41, unspent))
        assertFalse(releaseRevertedInputs(store, records, outcome, 43, setOf(records.first().noteId)))
        assertFalse(releaseRevertedInputs(store, records, outcome.copy(hash = "another tx"), 43, unspent))
        assertFalse(releaseRevertedInputs(store, records, outcome.copy(status = "confirmed"), 43, unspent))
        assertEquals(records, store.listReservations())
        assertTrue(releaseRevertedInputs(store, records, outcome, 42, unspent))
        val recovered = store.listReservations()
        assertTrue(
            recovered.all {
                it.status == NoteReservationStatus.FAILED &&
                    it.metadata["checked_height"] == "42" && it.metadata["tx_hash_checked"] == hash
            }
        )
        assertNull(store.findActiveReservationByLookupKey("alice", "key1"))
        assertFalse(releaseRevertedInputs(store, recovered, outcome, 43, unspent))
    }

    @Test fun ethereumSignatureAndMarooRootMatchGo() {
        signer(1).use { signer ->
            assertEquals("0x7e5f4552091a69125d5dfcb7b8c2659029395bdf", signer.evmAddress())
            // Independent Go secp256k1 compact signature for digest zero, normalized to r || s || parity.
            assertEquals(
                "a0b37f8fba683cc68f6574cd43b39f0343a50008bf6ccea9d13231d9e7e2e1e4" +
                    "11edc8d307254296264aebfc3dc76cd8b668373a072fd64665b50000e9fcce5201",
                Hex.encode(signer.signEvmHash(ByteArray(32)))
            )
            signer.marooMaterial().use { material ->
                assertEquals("3b955823a4b7a4ce4b9f1d0b64ecab9882d82d5c495780c25e85ce361ee24d15", material.rootFingerprint.toHex())
            }
        }
    }

    @Test fun transferNoteIsRecoverableOnlyByItsRecipientAfterReopening() {
        val core = ClairveilCore()
        val cipher = V2NoteCipher()
        val asset = AssetId("aokrw")
        val output = signer(2).use { signer ->
            signer.marooMaterial().use { bob ->
                val note = core.createNote(asset, BaseUnits.of(3), bob.shieldedAddress)
                cipher.encryptTransfer(note, 0) to core.noteCommitment(note)
            }
        }
        signer(1).use {
            it.marooMaterial().use { alice ->
                assertNull(cipher.recover(output.first, alice, output.second, 0, asset))
            }
        }
        signer(2).use {
            it.marooMaterial().use { bob ->
                assertEquals(BaseUnits.of(3), cipher.recover(output.first, bob, output.second, 0, asset)?.amount)
            }
        }
    }
}
