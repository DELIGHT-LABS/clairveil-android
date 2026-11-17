package io.clairveil.reservation

internal fun replanEvidenceMetadata(evidence: NoteReservationReplanEvidence): Map<String, String> =
    buildMap {
        if (evidence.nullifierUnspentConfirmed) put("nullifier_unspent_confirmed", "true")
        if (evidence.txAbsentOrFailedConfirmed) put("tx_absent_or_failed_confirmed", "true")
        if (evidence.proofDiscarded) put("proof_discarded", "true")
        if (evidence.authoritativeExpiryConfirmed) put("authoritative_expiry_confirmed", "true")
        evidence.checkedHeight?.let { put("checked_height", it.toString()) }
        if (evidence.txHashChecked.isNotBlank()) put("tx_hash_checked", evidence.txHashChecked)
        if (evidence.proofDiscarded) put("no_broadcast_attempt", "true")
    }

public fun isActiveReservationStatus(status: NoteReservationStatus): Boolean =
    NoteReservationPolicy.isActive(status)

public fun canTransitionReservation(
    from: NoteReservationStatus,
    to: NoteReservationStatus
): Boolean = NoteReservationPolicy.canTransition(from, to)

public fun requiresReservationLeaseToken(
    from: NoteReservationStatus,
    to: NoteReservationStatus
): Boolean = NoteReservationPolicy.requiresLeaseToken(from, to)

public fun canRecoverReservationAfterLeaseExpiry(
    from: NoteReservationStatus,
    to: NoteReservationStatus
): Boolean = NoteReservationPolicy.canRecoverAfterLeaseExpiry(from, to)
