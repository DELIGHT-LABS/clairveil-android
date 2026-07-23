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
                requireTransitionEvidence(record, transition)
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
            val relevant = recordsById.values
                .filter { record ->
                    record.ownerKeyId == ownerKeyId &&
                        (
                            record.nullifierLookupKey in spentByLookup.keys ||
                                record.operationSuccessEvidenceRequired
                            ) &&
                        NoteReservationPolicy.isActive(record.status)
                }
                .groupBy { it.operationId }

            val updated = relevant.values.flatMap { operationRecords ->
                val requiresOperationEvidence = operationRecords.any { it.operationSuccessEvidenceRequired }
                if (!requiresOperationEvidence) {
                    operationRecords
                        .filter { record -> record.nullifierLookupKey in spentByLookup.keys }
                        .filter { record -> NoteReservationPolicy.canTransition(record.status, NoteReservationStatus.CONFIRMED_SPENT) }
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
                } else {
                    reconcileOperationRecords(operationRecords, spentByLookup, now)
                }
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
        if (
            record.leaseUntilMillis <= now &&
            NoteReservationPolicy.canRecoverAfterLeaseExpiry(transition.from, transition.to)
        ) {
            return
        }
        requireLease(record, patch.leaseOwner.orEmpty(), patch.leaseToken.orEmpty(), now)
    }

    private fun requireTransitionEvidence(record: NoteReservationRecord, transition: NoteReservationTransition) {
        if (record.status == NoteReservationStatus.PROOF_READY && transition.to == NoteReservationStatus.SUBMITTED) {
            require(record.broadcastInFlight && record.broadcastAttemptCount > 0) {
                "ProofReady -> Submitted requires a durable broadcast attempt"
            }
            require(
                transition.patch.submittedTxHash?.isNotBlank() == true ||
                    transition.patch.txBytesHash?.isNotBlank() == true ||
                    record.submittedTxHash.isNotBlank() ||
                    record.txBytesHash.isNotBlank()
            ) {
                "ProofReady -> Submitted requires submitted tx hash or tx bytes hash"
            }
        }
        if (record.status == NoteReservationStatus.PROOF_READY && transition.to == NoteReservationStatus.UNKNOWN) {
            require(record.broadcastInFlight && record.broadcastAttemptCount > 0) {
                "ProofReady -> Unknown requires a durable broadcast attempt"
            }
            require(
                transition.patch.submittedTxHash?.isNotBlank() == true ||
                    transition.patch.txBytesHash?.isNotBlank() == true ||
                    transition.patch.signDocHash?.isNotBlank() == true ||
                    record.submittedTxHash.isNotBlank() ||
                    record.txBytesHash.isNotBlank() ||
                    record.signDocHash.isNotBlank()
            ) {
                "ProofReady -> Unknown without tx identity must go to ManualReview"
            }
        }
        if (record.status == NoteReservationStatus.PROOF_READY && transition.to == NoteReservationStatus.REPLAN_REQUIRED) {
            require(
                record.metadata["no_broadcast_attempt"] == "true" &&
                    record.metadata["relay_handed_off"] != "true"
            ) {
                "ProofReady -> ReplanRequired is not allowed after relay handoff or any broadcast boundary"
            }
            require(record.broadcastAttemptCount == 0 && !record.broadcastInFlight) {
                "ProofReady -> ReplanRequired requires proof-discard evidence before any broadcast attempt"
            }
            require(
                transition.patch.metadata["no_broadcast_attempt"] == "true" &&
                    transition.patch.metadata["proof_discarded"] == "true"
            ) {
                "ProofReady -> ReplanRequired requires no_broadcast_attempt and proof_discarded evidence"
            }
        }
        if (
            record.status in setOf(NoteReservationStatus.SUBMITTED, NoteReservationStatus.UNKNOWN) &&
            transition.to in setOf(NoteReservationStatus.REPLAN_REQUIRED, NoteReservationStatus.FAILED)
        ) {
            require(
                transition.patch.metadata["nullifier_unspent_confirmed"] == "true" &&
                    transition.patch.metadata["tx_absent_or_failed_confirmed"] == "true"
            ) {
                "${record.status.wireValue} -> ${transition.to.wireValue} requires nullifier_unspent_confirmed and tx_absent_or_failed_confirmed"
            }
        }
        if (
            record.status == NoteReservationStatus.MANUAL_REVIEW &&
            transition.to in setOf(NoteReservationStatus.RELEASED, NoteReservationStatus.REPLAN_REQUIRED, NoteReservationStatus.FAILED)
        ) {
            require(
                transition.patch.metadata["operator_approved"] == "true" &&
                    transition.patch.metadata["operator_id"].orEmpty().isNotBlank() &&
                    transition.patch.metadata["operator_approval_reference"].orEmpty().isNotBlank()
            ) {
                "ManualReview resolution requires operator approval evidence"
            }
        }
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
            operationSuccessEvidenceRequired = patch.operationSuccessEvidenceRequired
                ?: record.operationSuccessEvidenceRequired,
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

    private fun reconcileOperationRecords(
        records: List<NoteReservationRecord>,
        spentByLookup: Map<String, SpentReservationEvidence>,
        now: Long
    ): List<NoteReservationRecord> {
        val evidenceByReservation = records.associateWith { record -> spentByLookup[record.nullifierLookupKey] }
        val missingInputEvidence = evidenceByReservation.any { (_, evidence) -> evidence == null }
        val evidenceErrors = if (missingInputEvidence) {
            listOf("operation input evidence incomplete")
        } else {
            evidenceByReservation.flatMap { (record, evidence) ->
                evaluateOperationSuccess(record, checkNotNull(evidence).operationSuccessEvidence)
            }.distinct()
        }
        val operationStatus = when {
            missingInputEvidence -> NoteOperationStatus.MANUAL_REVIEW
            evidenceErrors.isEmpty() -> NoteOperationStatus.SUCCEEDED
            else -> NoteOperationStatus.CONFLICT_SPENT
        }
        val operationMetadata = mapOf(
            "operation_status" to operationStatus.wireValue,
            "operation_success_evidence_matches" to (operationStatus == NoteOperationStatus.SUCCEEDED).toString(),
            "operation_success_evidence_errors" to evidenceErrors.joinToString(";")
        )
        return records.mapNotNull { record ->
            val evidence = spentByLookup[record.nullifierLookupKey]
            val nextStatus = when {
                evidence != null && NoteReservationPolicy.canTransition(record.status, NoteReservationStatus.CONFIRMED_SPENT) ->
                    NoteReservationStatus.CONFIRMED_SPENT
                evidence == null && NoteReservationPolicy.canTransition(record.status, NoteReservationStatus.MANUAL_REVIEW) ->
                    NoteReservationStatus.MANUAL_REVIEW
                else -> null
            } ?: return@mapNotNull null
            applyPatch(
                record = record,
                status = nextStatus,
                patch = NoteReservationPatch(
                    metadata = record.metadata + evidence?.metadata.orEmpty() + operationMetadata + mapOf(
                        "nullifier_spent" to (evidence != null).toString()
                    )
                ),
                now = now
            )
        }
    }

    private fun evaluateOperationSuccess(
        record: NoteReservationRecord,
        evidence: NoteReservationOperationSuccessEvidence?
    ): List<String> {
        if (evidence == null) return listOf("operation success evidence missing")
        val errors = mutableListOf<String>()
        val actualTxHash = normalizeIdentity(evidence.txHash)
        val actualTxBytesHash = normalizeIdentity(evidence.txBytesHash)
        val expectedTxHash = normalizeIdentity(record.submittedTxHash)
        val expectedTxBytesHash = normalizeIdentity(record.txBytesHash)
        val identityMatches =
            actualTxHash.isNotBlank() && expectedTxHash.isNotBlank() && actualTxHash == expectedTxHash ||
                actualTxBytesHash.isNotBlank() &&
                expectedTxBytesHash.isNotBlank() &&
                actualTxBytesHash == expectedTxBytesHash
        if (actualTxHash.isBlank() && actualTxBytesHash.isBlank()) {
            errors += "tx_hash_or_tx_bytes identity missing"
        }
        if (expectedTxHash.isBlank() && expectedTxBytesHash.isBlank()) {
            errors += "persisted tx_hash_or_tx_bytes identity missing"
        }
        if (
            (actualTxHash.isNotBlank() || actualTxBytesHash.isNotBlank()) &&
            (expectedTxHash.isNotBlank() || expectedTxBytesHash.isNotBlank()) &&
            !identityMatches
        ) {
            errors += "tx_hash_or_tx_bytes mismatch"
        }
        if (record.signDocHash.isNotBlank() && evidence.signDocHash.isNotBlank() &&
            normalizeIdentity(record.signDocHash) != normalizeIdentity(evidence.signDocHash)
        ) {
            errors += "sign_doc_hash mismatch"
        }
        if (evidence.txSucceeded == false) errors += "tx_result indicates failure"
        compareEvidence("expected_output_commitment", record.expectedOutputCommitment, evidence.outputCommitment, errors)
        compareEvidence("expected_disclosure_digest", record.expectedDisclosureDigest, evidence.disclosureDigest, errors)
        compareEvidence("expected_recipient_hash", record.expectedRecipientHash, evidence.recipientHash, errors)
        if (record.expectedAmount.isNotBlank()) {
            compareEvidence("expected_amount", record.expectedAmount, evidence.amount, errors, caseInsensitive = false)
        }
        compareEvidence("expected_amount_hash", record.expectedAmountHash, evidence.amountHash, errors)
        compareEvidence("expected_denom", record.expectedDenom, evidence.denom, errors, caseInsensitive = false)
        if (record.batchItemIndexKnown) {
            if (!evidence.batchItemIndexKnown) {
                errors += "batch_item_index missing"
            } else if (record.batchItemIndex != evidence.batchItemIndex) {
                errors += "batch_item_index mismatch"
            }
        }
        return errors.distinct()
    }

    private fun compareEvidence(
        field: String,
        expected: String,
        actual: String,
        errors: MutableList<String>,
        caseInsensitive: Boolean = true
    ) {
        if (expected.isBlank()) {
            errors += "$field expected value missing"
            return
        }
        if (actual.isBlank()) {
            errors += "$field missing"
            return
        }
        val left = expected.trim()
        val right = actual.trim()
        val matches = if (caseInsensitive) left.equals(right, ignoreCase = true) else left == right
        if (!matches) errors += "$field mismatch"
    }

    private fun normalizeIdentity(value: String): String =
        value.trim().lowercase().removePrefix("0x")
}
