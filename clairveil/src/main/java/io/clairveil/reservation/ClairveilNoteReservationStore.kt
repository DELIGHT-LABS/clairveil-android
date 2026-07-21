package io.clairveil.reservation

public interface ClairveilNoteReservationStore {
    public suspend fun listReservations(filter: NoteReservationFilter = NoteReservationFilter()): List<NoteReservationRecord>

    public suspend fun getReservation(reservationId: String): NoteReservationRecord

    public suspend fun createReservationBatch(records: List<InitialNoteReservationRecord>): List<NoteReservationRecord>

    public suspend fun compareAndSetReservationStatusBatch(
        transitions: List<NoteReservationTransition>
    ): List<NoteReservationRecord>

    public suspend fun releaseReservationBatch(
        reservationIds: List<String>,
        ownerKeyId: String,
        leaseOwner: String = "",
        leaseToken: String = ""
    ): List<NoteReservationRecord>

    public suspend fun findActiveReservationByLookupKey(
        ownerKeyId: String,
        lookupKey: String
    ): NoteReservationRecord?

    public suspend fun findReservationsByLookupKey(
        ownerKeyId: String,
        lookupKey: String
    ): List<NoteReservationRecord>

    public suspend fun reconcileSpentByLookupKeys(
        ownerKeyId: String,
        spentNotes: List<SpentReservationEvidence>
    ): List<NoteReservationRecord>
}

public class InMemoryClairveilNoteReservationStore(
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : ClairveilNoteReservationStore {
    private val recordsById = LinkedHashMap<String, NoteReservationRecord>()

    override suspend fun listReservations(filter: NoteReservationFilter): List<NoteReservationRecord> {
        return synchronized(this) {
            recordsById.values
                .asSequence()
                .filter { record -> filter.ownerKeyId == null || record.ownerKeyId == filter.ownerKeyId }
                .filter { record -> filter.statuses == null || record.status in filter.statuses }
                .let { sequence -> filter.limit?.let(sequence::take) ?: sequence }
                .toList()
        }
    }

    override suspend fun getReservation(reservationId: String): NoteReservationRecord {
        return synchronized(this) {
            recordsById[reservationId]
                ?: throw IllegalStateException("Reservation does not exist: $reservationId")
        }
    }

    override suspend fun createReservationBatch(records: List<InitialNoteReservationRecord>): List<NoteReservationRecord> {
        if (records.isEmpty()) return emptyList()
        return synchronized(this) {
            val now = clockMillis()
            val blockedKeys = blockedLookupKeys(recordsById.values)
            val createdKeys = LinkedHashSet<Pair<String, String>>()
            val created = records.map { record ->
                require(record.reservationId !in recordsById) {
                    "Reservation already exists: ${record.reservationId}"
                }
                val activeKey = record.ownerKeyId to record.nullifierLookupKey
                require(activeKey !in blockedKeys && createdKeys.add(activeKey)) {
                    "Active reservation already exists for note lookup key"
                }
                NoteReservationRecord(
                    reservationId = record.reservationId,
                    operationId = record.operationId,
                    ownerKeyId = record.ownerKeyId,
                    nullifierLookupKey = record.nullifierLookupKey,
                    nullifierLookupKeyId = record.nullifierLookupKeyId,
                    status = NoteReservationStatus.RESERVED,
                    kind = record.kind,
                    noteId = record.noteId,
                    amount = record.amount,
                    txHash = record.txHash,
                    height = record.height,
                    sequence = record.sequence,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                    metadata = record.metadata
                )
            }
            created.forEach { record -> recordsById[record.reservationId] = record }
            created
        }
    }

    override suspend fun compareAndSetReservationStatusBatch(
        transitions: List<NoteReservationTransition>
    ): List<NoteReservationRecord> {
        if (transitions.isEmpty()) return emptyList()
        return synchronized(this) {
            val now = clockMillis()
            val current = transitions.map { transition ->
                val record = recordsById[transition.reservationId]
                    ?: throw IllegalStateException("Reservation does not exist: ${transition.reservationId}")
                require(record.status == transition.from) {
                    "Reservation compare-and-set failed for ${transition.reservationId}: expected ${transition.from}, got ${record.status}"
                }
                require(transition.from == transition.to || NoteReservationPolicy.canTransition(transition.from, transition.to)) {
                    "Invalid reservation transition: ${transition.from.wireValue} -> ${transition.to.wireValue}"
                }
                requireLeaseIfNeeded(record, transition)
                record
            }
            val updated = current.zip(transitions).map { (record, transition) ->
                applyPatch(record, transition.to, transition.patch, now)
            }
            updated.forEach { record -> recordsById[record.reservationId] = record }
            updated
        }
    }

    override suspend fun releaseReservationBatch(
        reservationIds: List<String>,
        ownerKeyId: String,
        leaseOwner: String,
        leaseToken: String
    ): List<NoteReservationRecord> {
        if (reservationIds.isEmpty()) return emptyList()
        return synchronized(this) {
            val now = clockMillis()
            val updated = reservationIds.map { reservationId ->
                val record = recordsById[reservationId]
                    ?: throw IllegalStateException("Reservation does not exist: $reservationId")
                require(record.ownerKeyId == ownerKeyId) { "Reservation owner mismatch" }
                val nextStatus = when (record.status) {
                    NoteReservationStatus.RESERVED -> NoteReservationStatus.RELEASED
                    NoteReservationStatus.PROVING -> {
                        requireLease(record, leaseOwner, leaseToken, now)
                        NoteReservationStatus.RELEASED
                    }
                    else -> error("Reservation rollback requires Reserved or Proving status: ${record.status.wireValue}")
                }
                applyPatch(
                    record = record,
                    status = nextStatus,
                    patch = NoteReservationPatch(
                        leaseOwner = "",
                        leaseToken = "",
                        leaseUntilMillis = 0L,
                        broadcastInFlight = false
                    ),
                    now = now
                )
            }
            updated.forEach { record -> recordsById[record.reservationId] = record }
            updated
        }
    }

    override suspend fun findActiveReservationByLookupKey(
        ownerKeyId: String,
        lookupKey: String
    ): NoteReservationRecord? {
        return synchronized(this) {
            recordsById.values.firstOrNull { record ->
                record.ownerKeyId == ownerKeyId &&
                    record.nullifierLookupKey == lookupKey &&
                    NoteReservationPolicy.isActive(record.status)
            }
        }
    }

    override suspend fun findReservationsByLookupKey(
        ownerKeyId: String,
        lookupKey: String
    ): List<NoteReservationRecord> {
        return synchronized(this) {
            recordsById.values.filter { record ->
                record.ownerKeyId == ownerKeyId && record.nullifierLookupKey == lookupKey
            }
        }
    }

    override suspend fun reconcileSpentByLookupKeys(
        ownerKeyId: String,
        spentNotes: List<SpentReservationEvidence>
    ): List<NoteReservationRecord> {
        if (spentNotes.isEmpty()) return emptyList()
        return synchronized(this) {
            val now = clockMillis()
            val spentByLookup = spentNotes.associateBy { it.lookupKey }
            val updated = recordsById.values
                .filter { record ->
                    record.ownerKeyId == ownerKeyId &&
                        record.nullifierLookupKey in spentByLookup.keys &&
                        NoteReservationPolicy.canTransition(
                            record.status,
                            NoteReservationStatus.CONFIRMED_SPENT
                        )
                }
                .map { record ->
                    val evidence = checkNotNull(spentByLookup[record.nullifierLookupKey])
                    applyPatch(
                        record = record,
                        status = NoteReservationStatus.CONFIRMED_SPENT,
                        patch = NoteReservationPatch(
                            metadata = record.metadata + evidence.metadata + mapOf("nullifier_spent" to "true")
                        ),
                        now = now
                    )
                }
            updated.forEach { record -> recordsById[record.reservationId] = record }
            updated
        }
    }

    private fun blockedLookupKeys(records: Collection<NoteReservationRecord>): Set<Pair<String, String>> =
        records
            .filter {
                NoteReservationPolicy.isActive(it.status) ||
                    it.status == NoteReservationStatus.CONFIRMED_SPENT
            }
            .mapTo(LinkedHashSet()) { it.ownerKeyId to it.nullifierLookupKey }

    private fun requireLeaseIfNeeded(record: NoteReservationRecord, transition: NoteReservationTransition) {
        if (!NoteReservationPolicy.requiresLeaseToken(transition.from, transition.to)) return
        val now = clockMillis()
        val patch = transition.patch
        if (record.leaseToken.isBlank()) {
            require(patch.leaseOwner?.isNotBlank() == true) { "Reservation lease owner is required" }
            require(patch.leaseToken?.isNotBlank() == true) { "Reservation lease token is required" }
            require((patch.leaseUntilMillis ?: 0L) > now) { "Reservation lease must be active" }
            return
        }
        requireLease(record, patch.leaseOwner.orEmpty(), patch.leaseToken.orEmpty(), now)
    }

    private fun requireLease(
        record: NoteReservationRecord,
        leaseOwner: String,
        leaseToken: String,
        now: Long
    ) {
        require(record.leaseOwner == leaseOwner && record.leaseToken == leaseToken) {
            "Reservation lease token mismatch"
        }
        require(record.leaseUntilMillis > now) { "Reservation lease expired" }
    }

    private fun applyPatch(
        record: NoteReservationRecord,
        status: NoteReservationStatus,
        patch: NoteReservationPatch,
        now: Long
    ): NoteReservationRecord {
        requireWriteOnce("payload_hash", record.payloadHash, patch.payloadHash)
        requireWriteOnce("expected_output_commitment", record.expectedOutputCommitment, patch.expectedOutputCommitment)
        requireWriteOnce("expected_disclosure_digest", record.expectedDisclosureDigest, patch.expectedDisclosureDigest)
        requireWriteOnce("expected_recipient_hash", record.expectedRecipientHash, patch.expectedRecipientHash)
        requireWriteOnce("expected_amount", record.expectedAmount, patch.expectedAmount)
        requireWriteOnce("expected_amount_hash", record.expectedAmountHash, patch.expectedAmountHash)
        requireWriteOnce("expected_denom", record.expectedDenom, patch.expectedDenom)
        requireWriteOnce("sign_doc_hash", record.signDocHash, patch.signDocHash)
        requireWriteOnce("tx_bytes_hash", record.txBytesHash, patch.txBytesHash)
        requireWriteOnce("submitted_tx_hash", record.submittedTxHash, patch.submittedTxHash)
        patch.batchItemIndex?.let { require(!record.batchItemIndexKnown || record.batchItemIndex == it) }
        patch.batchItemIndexKnown?.let { require(!record.batchItemIndexKnown || record.batchItemIndexKnown == it) }
        patch.broadcastAttemptCount?.let { require(it >= record.broadcastAttemptCount) }

        return record.copy(
            status = status,
            leaseOwner = patch.leaseOwner ?: record.leaseOwner,
            leaseToken = patch.leaseToken ?: record.leaseToken,
            leaseUntilMillis = patch.leaseUntilMillis ?: record.leaseUntilMillis,
            lastHeartbeatAtMillis = patch.lastHeartbeatAtMillis ?: record.lastHeartbeatAtMillis,
            payloadHash = patch.payloadHash ?: record.payloadHash,
            expectedOutputCommitment = patch.expectedOutputCommitment ?: record.expectedOutputCommitment,
            expectedDisclosureDigest = patch.expectedDisclosureDigest ?: record.expectedDisclosureDigest,
            expectedRecipientHash = patch.expectedRecipientHash ?: record.expectedRecipientHash,
            expectedAmount = patch.expectedAmount ?: record.expectedAmount,
            expectedAmountHash = patch.expectedAmountHash ?: record.expectedAmountHash,
            expectedDenom = patch.expectedDenom ?: record.expectedDenom,
            batchItemIndex = patch.batchItemIndex ?: record.batchItemIndex,
            batchItemIndexKnown = patch.batchItemIndexKnown ?: record.batchItemIndexKnown,
            signDocHash = patch.signDocHash ?: record.signDocHash,
            txBytesHash = patch.txBytesHash ?: record.txBytesHash,
            submittedTxHash = patch.submittedTxHash ?: record.submittedTxHash,
            broadcastAttemptCount = patch.broadcastAttemptCount ?: record.broadcastAttemptCount,
            broadcastInFlight = patch.broadcastInFlight ?: record.broadcastInFlight,
            lastBroadcastError = patch.lastBroadcastError ?: record.lastBroadcastError,
            updatedAtMillis = now,
            metadata = record.metadata + patch.metadata
        )
    }

    private fun requireWriteOnce(field: String, current: String, next: String?) {
        if (next == null || next.isBlank() || current.isBlank() || current == next) return
        error("Reservation evidence field is write-once: $field")
    }
}
