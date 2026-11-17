package io.clairveil.reservation

public object NoteReservationPolicy {
    public val activeStatuses: Set<NoteReservationStatus> = java.util.Collections.unmodifiableSet(
        setOf(
            NoteReservationStatus.RESERVED,
            NoteReservationStatus.PROVING,
            NoteReservationStatus.PROOF_READY,
            NoteReservationStatus.SUBMITTED,
            NoteReservationStatus.UNKNOWN,
            NoteReservationStatus.MANUAL_REVIEW
        )
    )

    private val allowedTransitions: Set<Pair<NoteReservationStatus, NoteReservationStatus>> = setOf(
        NoteReservationStatus.DISCOVERED to NoteReservationStatus.AVAILABLE,
        NoteReservationStatus.DISCOVERED to NoteReservationStatus.FAILED,
        NoteReservationStatus.AVAILABLE to NoteReservationStatus.RESERVED,
        NoteReservationStatus.RESERVED to NoteReservationStatus.PROVING,
        NoteReservationStatus.RESERVED to NoteReservationStatus.RELEASED,
        NoteReservationStatus.RESERVED to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.RESERVED to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.PROVING to NoteReservationStatus.PROOF_READY,
        NoteReservationStatus.PROVING to NoteReservationStatus.RESERVED,
        NoteReservationStatus.PROVING to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.PROVING to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.SUBMITTED,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.UNKNOWN,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.CONFIRMED_SPENT,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.SUBMITTED to NoteReservationStatus.CONFIRMED_SPENT,
        NoteReservationStatus.SUBMITTED to NoteReservationStatus.FAILED,
        NoteReservationStatus.SUBMITTED to NoteReservationStatus.UNKNOWN,
        NoteReservationStatus.SUBMITTED to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.SUBMITTED to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.UNKNOWN to NoteReservationStatus.CONFIRMED_SPENT,
        NoteReservationStatus.UNKNOWN to NoteReservationStatus.FAILED,
        NoteReservationStatus.UNKNOWN to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.UNKNOWN to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.MANUAL_REVIEW to NoteReservationStatus.CONFIRMED_SPENT,
        NoteReservationStatus.MANUAL_REVIEW to NoteReservationStatus.FAILED,
        NoteReservationStatus.MANUAL_REVIEW to NoteReservationStatus.RELEASED,
        NoteReservationStatus.MANUAL_REVIEW to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.FAILED to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.RELEASED to NoteReservationStatus.AVAILABLE,
        NoteReservationStatus.REPLAN_REQUIRED to NoteReservationStatus.RESERVED,
        NoteReservationStatus.REPLAN_REQUIRED to NoteReservationStatus.FAILED,
        NoteReservationStatus.REPLAN_REQUIRED to NoteReservationStatus.MANUAL_REVIEW
    )

    private val leaseRequiredTransitions: Set<Pair<NoteReservationStatus, NoteReservationStatus>> = setOf(
        NoteReservationStatus.RESERVED to NoteReservationStatus.PROVING,
        NoteReservationStatus.PROVING to NoteReservationStatus.RESERVED,
        NoteReservationStatus.PROVING to NoteReservationStatus.PROOF_READY,
        NoteReservationStatus.PROVING to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.PROVING to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.SUBMITTED,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.UNKNOWN,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.MANUAL_REVIEW
    )

    private val expiredLeaseRecoveryTransitions: Set<Pair<NoteReservationStatus, NoteReservationStatus>> = setOf(
        NoteReservationStatus.PROVING to NoteReservationStatus.REPLAN_REQUIRED,
        NoteReservationStatus.PROVING to NoteReservationStatus.MANUAL_REVIEW,
        NoteReservationStatus.PROOF_READY to NoteReservationStatus.MANUAL_REVIEW
    )

    public fun isActive(status: NoteReservationStatus): Boolean = status in activeStatuses

    public fun canTransition(from: NoteReservationStatus, to: NoteReservationStatus): Boolean =
        (from to to) in allowedTransitions

    public fun requiresLeaseToken(from: NoteReservationStatus, to: NoteReservationStatus): Boolean =
        (from to to) in leaseRequiredTransitions

    public fun canRecoverAfterLeaseExpiry(from: NoteReservationStatus, to: NoteReservationStatus): Boolean =
        (from to to) in expiredLeaseRecoveryTransitions
}
