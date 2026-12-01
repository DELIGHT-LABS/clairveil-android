package io.clairveil.sample.maroo

import io.clairveil.reservation.ClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationPatch
import io.clairveil.reservation.NoteReservationRecord
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.reservation.NoteReservationTransition
import org.json.JSONException
import org.json.JSONObject

internal data class MarooReceiptOutcome(val hash: String, val height: Long, val status: String)

internal fun MarooPrivacyAbi.classifyReceipt(hash: String, payer: String, expectedEvent: JSONObject?, receipt: JSONObject): MarooReceiptOutcome {
    require(receipt.getString("transactionHash").equals(hash, true))
    require(receipt.getString("to").equals(deployment.address, true) && receipt.getString("from").equals(payer, true))
    val block = receipt.getString("blockNumber")
    require(block.matches(Regex("0x[1-9a-fA-F][0-9a-fA-F]*")))
    val height = block.substring(2).toLong(16)
    val status = when (receipt.getString("status")) {
        "0x0" -> "failed_on_chain"
        "0x1" -> if (expectedEvent == null) {
            "included_unverified"
        } else {
            try {
                validateExpectedEvent(expectedEvent, receipt)
                "confirmed"
            } catch (_: IllegalArgumentException) {
                "included_unverified"
            } catch (_: JSONException) {
                "included_unverified"
            }
        }
        else -> error("Unrecognized EVM receipt status")
    }
    return MarooReceiptOutcome(hash, height, status)
}

/** All records must come from this operation in the selected owner's reservation store. */
internal suspend fun releaseRevertedInputs(
    store: ClairveilNoteReservationStore,
    records: List<NoteReservationRecord>,
    outcome: MarooReceiptOutcome,
    checkedHeight: Long,
    verifiedUnspentNoteIds: Set<String>
): Boolean {
    if (outcome.status != "failed_on_chain" || checkedHeight < outcome.height || records.isEmpty()) return false
    if (!records.all {
        it.status in setOf(NoteReservationStatus.SUBMITTED, NoteReservationStatus.UNKNOWN) &&
            it.submittedTxHash.equals(outcome.hash, true) && it.noteId in verifiedUnspentNoteIds
    }
    ) {
        return false
    }
    val evidence = mapOf(
        "nullifier_unspent_confirmed" to "true",
        "tx_absent_or_failed_confirmed" to "true",
        "checked_height" to checkedHeight.toString(),
        "tx_hash_checked" to outcome.hash
    )
    store.compareAndSetReservationStatusBatch(
        records.map {
            NoteReservationTransition(
                it.reservationId,
                it.status,
                NoteReservationStatus.FAILED,
                NoteReservationPatch(broadcastInFlight = false, metadata = evidence)
            )
        }
    )
    return true
}
