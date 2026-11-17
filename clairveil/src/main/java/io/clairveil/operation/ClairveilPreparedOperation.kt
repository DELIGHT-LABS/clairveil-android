package io.clairveil.operation

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.core.transaction.TxResult
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationBatch
import io.clairveil.reservation.NoteReservationReplanEvidence
import io.clairveil.reservation.NoteReservationStatus
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** A trusted-wallet preparation. This object is not a DApp response or a durable journal. */
public class ClairveilPreparedOperation<T> internal constructor(
    public val request: T,
    private val manager: ClairveilNoteReservationManager,
    private var reservation: NoteReservationBatch,
    private val submitter: suspend (T, PrivacySubmissionObserver) -> TxResult,
    private val handoffAllowed: Boolean = true,
    private val beforeHandoff: (suspend (T) -> Unit)? = null
) {
    private var consumed = false

    public val operationId: String = reservation.operationId
    public val payloadHash: String = reservation.reservations.map { it.payloadHash }.distinct().singleOrNull().orEmpty()

    /** The host approves this operation before handing it to the chain adapter. Never retry an ambiguous write. */
    public suspend fun submit(journal: PrivacySubmissionObserver = PrivacySubmissionObserver.untracked): TxResult {
        consume()
        var bytesHash = ""
        var acceptedHash = ""
        var predictedHash = ""
        val observer = object : PrivacySubmissionObserver {
            override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) {
                check(bytesHash.isEmpty() && signedTransaction.isNotEmpty()) { "Invalid broadcast attempt" }
                val hash = Hex.encode(CryptoPrimitives.sha256(signedTransaction))
                reservation = manager.markBroadcastAttempting(reservation, txHash = expectedTxHash, txBytesHash = hash)
                predictedHash = expectedTxHash
                bytesHash = hash
                journal.beforeBroadcast(signedTransaction.copyOf(), expectedTxHash)
            }

            override suspend fun accepted(txHash: String) {
                check(bytesHash.isNotEmpty() && acceptedHash.isEmpty() && txHash.isNotBlank()) { "Invalid broadcast acknowledgement" }
                check(predictedHash.isEmpty() || predictedHash.equals(txHash, ignoreCase = true)) { "Acknowledgement does not match the signed transaction" }
                acceptedHash = predictedHash.ifEmpty { txHash }
                withContext(NonCancellable) {
                    reservation = manager.markSubmitted(reservation, acceptedHash, txBytesHash = bytesHash)
                    journal.accepted(acceptedHash)
                }
            }
        }
        try {
            reservation = manager.renewLease(reservation)
            val result = submitter(request, observer)
            check(acceptedHash.isNotEmpty() && result.txHash.equals(acceptedHash, ignoreCase = true)) { "Missing or inconsistent broadcast acknowledgement" }
            return result
        } catch (error: Throwable) {
            runCatching {
                withContext(NonCancellable) {
                    if (bytesHash.isEmpty()) {
                        manager.markReplanRequired(
                            reservation,
                            "Submission stopped before broadcast",
                            from = NoteReservationStatus.PROOF_READY,
                            evidence = NoteReservationReplanEvidence(proofDiscarded = true),
                            metadata = mapOf("no_broadcast_attempt" to "true")
                        )
                    } else {
                        val records = reservation.reservationIds.map { manager.store.getReservation(it) }
                        if (acceptedHash.isEmpty() || !records.all { it.status == NoteReservationStatus.SUBMITTED && it.submittedTxHash == acceptedHash }) {
                            manager.markUnknown(reservation, "Broadcast requires reconciliation", txHash = acceptedHash.ifEmpty { predictedHash }, txBytesHash = bytesHash)
                        }
                    }
                }
            }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    /**
     * Discard an unsubmitted local preparation after the host declines approval.
     * Never use this to release a payload exported to a relayer or submitted outside this handle.
     * A failed persistence attempt also consumes the handle; recover through the reservation store.
     */
    public suspend fun discard() {
        consume()
        withContext(NonCancellable) {
            reservation = manager.markReplanRequired(
                reservation,
                "Host discarded preparation before submission",
                from = NoteReservationStatus.PROOF_READY,
                evidence = NoteReservationReplanEvidence(proofDiscarded = true)
            )
        }
    }

    /** Record export to a relayer; the host must reconcile rather than locally discard or submit. */
    public suspend fun handoff(payloadHash: String): T {
        check(handoffAllowed) { "This operation cannot be handed to a relayer; only the final V2 withdrawal may be relayed" }
        consume()
        try {
            beforeHandoff?.invoke(request)
        } catch (error: Throwable) {
            try {
                withContext(NonCancellable) {
                    manager.markReplanRequired(reservation, "Relay preflight stopped before export", from = NoteReservationStatus.PROOF_READY, evidence = NoteReservationReplanEvidence(proofDiscarded = true))
                }
            } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
        reservation = manager.renewLease(reservation)
        reservation = manager.recordRelayHandoff(reservation, payloadHash)
        return request
    }

    private fun consume() {
        synchronized(this) {
            check(!consumed) { "Prepared operation was already submitted, handed off or discarded; reconcile before retrying" }
            consumed = true
        }
    }
}
