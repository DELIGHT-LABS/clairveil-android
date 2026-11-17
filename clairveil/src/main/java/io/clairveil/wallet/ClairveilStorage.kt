package io.clairveil.wallet

import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.ClairveilNoteReservationStore
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.PrivacyNoteScope

/** Borrows the host stores and owns the reservation index factory. journal must durably record intent before returning its observer. */
public class ClairveilStorage(
    public val notes: ClairveilNoteStore,
    public val reservationIndex: ClairveilReservationIndex,
    internal val journal: suspend (ClairveilTransactionRecord) -> PrivacySubmissionObserver
) : AutoCloseable {
    /** Existing observer-only integrations must persist the intent before calling submit or handoff themselves. */
    public constructor(
        notes: ClairveilNoteStore,
        reservations: ClairveilNoteReservationStore,
        reservationIndexKey: ByteArray,
        submissions: (operationId: String) -> PrivacySubmissionObserver
    ) : this(notes, ClairveilReservationIndex(reservations, reservationIndexKey), { submissions(it.operationId) })

    internal fun manager(scope: PrivacyNoteScope): ClairveilNoteReservationManager = reservationIndex.manager(scope)

    override fun close() { reservationIndex.close() }
    override fun toString(): String = "ClairveilStorage(<redacted>)"
}
