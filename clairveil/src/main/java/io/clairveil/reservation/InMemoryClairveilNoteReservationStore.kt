package io.clairveil.reservation

public class InMemoryClairveilNoteReservationStore(
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : ClairveilNoteReservationStore {
    private val recordsById = LinkedHashMap<String, NoteReservationRecord>()

    public companion object {
        private fun frozen(metadata: Map<String, String>): Map<String, String> =
            java.util.Collections.unmodifiableMap(HashMap(metadata))

        /** Restore trusted host-storage records without renewing leases or resurrecting proof handles. */
        public fun restore(records: List<NoteReservationRecord>, clockMillis: () -> Long = { System.currentTimeMillis() }): InMemoryClairveilNoteReservationStore {
            val restored = records.map { it.copy(metadata = frozen(it.metadata)) }
            require(restored.map { it.reservationId }.distinct().size == restored.size) { "Duplicate persisted reservation IDs" }
            val blocked = restored.filter { NoteReservationPolicy.isActive(it.status) || it.status == NoteReservationStatus.CONFIRMED_SPENT }
            require(blocked.map { it.ownerKeyId to it.nullifierLookupKey }.distinct().size == blocked.size) { "Conflicting persisted note reservations" }
            restored.forEach {
                require(it.height >= 0 && it.sequence >= 0 && it.leaseUntilMillis >= 0 && it.broadcastAttemptCount >= 0)
                require(it.leaseOwner.isBlank() == it.leaseToken.isBlank()) { "Incomplete persisted reservation lease" }
                require(!it.broadcastInFlight || it.broadcastAttemptCount > 0) { "Missing persisted broadcast attempt" }
            }
            return InMemoryClairveilNoteReservationStore(clockMillis).also { store -> restored.forEach { store.recordsById[it.reservationId] = it } }
        }
    }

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
            val existingOperations = recordsById.values.mapTo(HashSet()) { it.ownerKeyId to it.operationId }
            require(records.none { (it.ownerKeyId to it.operationId) in existingOperations }) { "An operation must reserve all its inputs together" }
            require(records.distinctBy { it.reservationId }.size == records.size) { "Duplicate reservation IDs in batch" }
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
                    metadata = frozen(record.metadata)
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
            requireCompleteOperations(transitions.map { it.reservationId })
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
            require(updated.groupBy { it.ownerKeyId to it.operationId }.values.all { group -> group.all { it.status == group.first().status } }) {
                "Inputs of one operation cannot enter different reservation states"
            }
            val reactivated = updated.filter { NoteReservationPolicy.isActive(it.status) || it.status == NoteReservationStatus.CONFIRMED_SPENT }
            val updatedIds = updated.mapTo(HashSet()) { it.reservationId }
            val unaffected = recordsById.values.filterNot { it.reservationId in updatedIds }
            val blocked = blockedLookupKeys(unaffected).toMutableSet()
            require(reactivated.all { blocked.add(it.ownerKeyId to it.nullifierLookupKey) }) { "Conflicting note reservation" }
            updated.forEach { record -> recordsById[record.reservationId] = record }
            updated
        }
    }

    /**
     * Trusted persistence adapter recovery, including an expired lease. Call only after proving
     * that the original owner cannot export this local proof and atomically checking/closing its
     * durable submission journal. A time limit alone is not proof of discard. This does not
     * replace fresh on-chain spend checks when planning another operation.
     */
    public suspend fun discardProvenUnsubmittedProof(
        operationId: String,
        ownerKeyId: String,
        reservationIds: List<String>,
        payloadHash: String,
        leaseOwner: String,
        leaseToken: String
    ): List<NoteReservationRecord> = synchronized(this) {
        require(reservationIds.isNotEmpty() && listOf(operationId, ownerKeyId, payloadHash, leaseOwner, leaseToken).all(String::isNotBlank))
        requireCompleteOperations(reservationIds)
        val records = reservationIds.map(recordsById::getValue)
        require(
            records.all {
                it.operationId == operationId && it.ownerKeyId == ownerKeyId && it.payloadHash == payloadHash &&
                    it.leaseOwner == leaseOwner && it.leaseToken == leaseToken && it.leaseUntilMillis > 0 &&
                    it.status == NoteReservationStatus.PROOF_READY && it.signDocHash.isEmpty() &&
                    it.txBytesHash.isEmpty() && it.submittedTxHash.isEmpty() && it.metadata["relay_handed_off"] in setOf(null, "false")
            }
        ) { "Proof discard evidence does not match the complete local reservation" }
        val now = clockMillis()
        val updated = records.map { record ->
            val patch = NoteReservationPatch(
                metadata = mapOf("no_broadcast_attempt" to "true", "proof_discarded" to "true")
            )
            val transition = NoteReservationTransition(record.reservationId, record.status, NoteReservationStatus.REPLAN_REQUIRED, patch)
            requireTransitionEvidence(record, transition)
            applyPatch(record, transition.to, patch, now)
        }
        updated.forEach { recordsById[it.reservationId] = it }
        updated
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
            requireCompleteOperations(reservationIds)
            val updated = reservationIds.map { reservationId ->
                val record = recordsById[reservationId]
                    ?: throw IllegalStateException("Reservation does not exist: $reservationId")
                require(record.ownerKeyId == ownerKeyId) { "Reservation owner mismatch" }
                val nextStatus = when (record.status) {
                    NoteReservationStatus.RESERVED -> {
                        requireClaimToken(record, leaseToken)
                        NoteReservationStatus.RELEASED
                    }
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
            val distinct = spentNotes.distinct()
            val spentByLookup = distinct.associateBy { it.lookupKey }
            require(spentByLookup.size == distinct.size) { "Conflicting spent evidence" }
            val relevant = recordsById.values
                .filter { it.ownerKeyId == ownerKeyId && NoteReservationPolicy.isActive(it.status) }
                .groupBy { it.operationId }

            val updated = relevant.values.filter { group -> group.any { it.nullifierLookupKey in spentByLookup } }.flatMap { operationRecords ->
                if (operationRecords.any { it.nullifierLookupKey !in spentByLookup || !NoteReservationPolicy.canTransition(it.status, NoteReservationStatus.CONFIRMED_SPENT) }) {
                    return@flatMap operationRecords.map { record ->
                        applyPatch(record, NoteReservationStatus.MANUAL_REVIEW, NoteReservationPatch(metadata = mapOf("reconcile_reason" to "incomplete_or_unexpected_spend")), now)
                    }
                }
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

    private fun requireCompleteOperations(ids: List<String>) {
        val selected = ids.toSet()
        require(selected.size == ids.size) { "Repeated reservation transition" }
        val groups = ids.mapTo(HashSet()) { id -> recordsById.getValue(id).let { it.ownerKeyId to it.operationId } }
        require(recordsById.values.none { (it.ownerKeyId to it.operationId) in groups && it.reservationId !in selected }) {
            "All inputs of a reservation operation must transition together"
        }
    }

    private fun requireClaimToken(record: NoteReservationRecord, token: String) {
        record.metadata[ClairveilNoteReservationManager.CLAIM_TOKEN_HASH_FIELD]?.let {
            require(token.isNotBlank() && ClairveilNoteReservationManager.sha256Hex(token.encodeToByteArray()) == it) { "Reservation claim token mismatch" }
        }
    }

    private fun requireLeaseIfNeeded(record: NoteReservationRecord, transition: NoteReservationTransition) {
        val now = clockMillis()
        val patch = transition.patch
        if (transition.from == transition.to && record.leaseToken.isNotBlank()) {
            requireLease(record, patch.leaseOwner.orEmpty(), patch.leaseToken.orEmpty(), now)
        }
        if (transition.from == NoteReservationStatus.RESERVED) requireClaimToken(record, patch.leaseToken.orEmpty())
        if (!NoteReservationPolicy.requiresLeaseToken(transition.from, transition.to)) return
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
        if (transition.from == NoteReservationStatus.PROOF_READY &&
            (transition.patch.broadcastInFlight == true || transition.patch.metadata["relay_handed_off"] == "true")
        ) {
            require(record.broadcastAttemptCount == 0 && !record.broadcastInFlight && record.metadata["relay_handed_off"] != "true") { "External submission boundary already crossed" }
        }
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
            transition.patch.metadata["direct_revert_height"]?.let { mined ->
                val height = mined.toLong()
                require(height > 0 && transition.patch.metadata.getValue("checked_height").toLong() >= height)
                require(record.submittedTxHash.isNotBlank() && record.submittedTxHash.equals(transition.patch.metadata["tx_hash_checked"], true))
                require(record.metadata["relay_handed_off"] != "true") { "A direct revert cannot release a handed-off proof" }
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
        require(!record.operationSuccessEvidenceRequired || patch.operationSuccessEvidenceRequired != false) { "Cannot disable required success evidence" }
        if (record.metadata["relay_handed_off"] == "true") {
            require(patch.metadata["relay_handed_off"] in setOf(null, "true")) { "Cannot erase a relay handoff" }
        }

        return record.copy(
            status = status,
            leaseOwner = patch.leaseOwner ?: record.leaseOwner,
            leaseToken = patch.leaseToken ?: record.leaseToken,
            leaseUntilMillis = patch.leaseUntilMillis ?: record.leaseUntilMillis,
            lastHeartbeatAtMillis = patch.lastHeartbeatAtMillis ?: record.lastHeartbeatAtMillis,
            payloadHash = patch.payloadHash?.takeIf(String::isNotBlank) ?: record.payloadHash,
            expectedOutputCommitment = patch.expectedOutputCommitment?.takeIf(String::isNotBlank) ?: record.expectedOutputCommitment,
            expectedDisclosureDigest = patch.expectedDisclosureDigest?.takeIf(String::isNotBlank) ?: record.expectedDisclosureDigest,
            expectedRecipientHash = patch.expectedRecipientHash?.takeIf(String::isNotBlank) ?: record.expectedRecipientHash,
            expectedAmount = patch.expectedAmount?.takeIf(String::isNotBlank) ?: record.expectedAmount,
            expectedAmountHash = patch.expectedAmountHash?.takeIf(String::isNotBlank) ?: record.expectedAmountHash,
            expectedDenom = patch.expectedDenom?.takeIf(String::isNotBlank) ?: record.expectedDenom,
            batchItemIndex = patch.batchItemIndex ?: record.batchItemIndex,
            batchItemIndexKnown = patch.batchItemIndexKnown ?: record.batchItemIndexKnown,
            operationSuccessEvidenceRequired = patch.operationSuccessEvidenceRequired
                ?: record.operationSuccessEvidenceRequired,
            signDocHash = patch.signDocHash?.takeIf(String::isNotBlank) ?: record.signDocHash,
            txBytesHash = patch.txBytesHash?.takeIf(String::isNotBlank) ?: record.txBytesHash,
            submittedTxHash = patch.submittedTxHash?.takeIf(String::isNotBlank) ?: record.submittedTxHash,
            broadcastAttemptCount = patch.broadcastAttemptCount ?: record.broadcastAttemptCount,
            broadcastInFlight = patch.broadcastInFlight ?: record.broadcastInFlight,
            lastBroadcastError = patch.lastBroadcastError ?: record.lastBroadcastError,
            updatedAtMillis = now,
            metadata = frozen(record.metadata + patch.metadata)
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
        val identities = listOf(actualTxHash to expectedTxHash, actualTxBytesHash to expectedTxBytesHash)
            .filter { (actual, expected) -> actual.isNotBlank() && expected.isNotBlank() }
        val identityMatches = identities.isNotEmpty() && identities.all { (actual, expected) -> actual == expected }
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
