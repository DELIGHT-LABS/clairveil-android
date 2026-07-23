package io.clairveil.reservation

import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.Hex
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferPlan
import io.clairveil.storage.StoredNote
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

public class ClairveilNoteReservationManager(
    public val ownerKeyId: String,
    nullifierLookupIndexKey: ByteArray,
    public val store: ClairveilNoteReservationStore = InMemoryClairveilNoteReservationStore(),
    public val nullifierLookupKeyId: String = DEFAULT_LOOKUP_KEY_ID,
    public val leaseOwner: String = "android-${randomHex(DEFAULT_ID_BYTES)}",
    public val leaseDurationMillis: Long = DEFAULT_LEASE_DURATION_MILLIS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val nullifierLookupIndexKey: ByteArray = nullifierLookupIndexKey.copyOf()

    init {
        require(ownerKeyId.isNotBlank()) { "ownerKeyId must not be blank" }
        require(nullifierLookupIndexKey.isNotEmpty()) { "nullifierLookupIndexKey must not be empty" }
        require(nullifierLookupKeyId.isNotBlank()) { "nullifierLookupKeyId must not be blank" }
        require(leaseOwner.isNotBlank()) { "leaseOwner must not be blank" }
        require(leaseDurationMillis > 0) { "leaseDurationMillis must be positive" }
    }

    public suspend fun filterAvailableStoredNotes(notes: List<StoredNote>): List<StoredNote> =
        notes.filterAvailable { note -> lookupKeyForStoredNote(note) }

    public suspend fun filterAvailableSpendableNotes(notes: List<SpendableNote>): List<SpendableNote> =
        notes.filterAvailable { note -> lookupKeyForSpendableNote(note) }

    public suspend fun reservePlan(
        plan: TransferPlan,
        kind: String = KIND_TRANSFER,
        operationId: String = "",
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch =
        reserveSpendableNotes(
            notes = plan.inputs,
            kind = kind,
            operationId = operationId,
            metadata = metadata
        )

    public suspend fun reserveSpendableNotes(
        notes: List<SpendableNote>,
        kind: String = KIND_TRANSFER,
        operationId: String = "",
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch {
        val selected = notes.distinctBy { note -> requiredNullifier(note).toHex() }
        val resolvedOperationId = operationId.ifBlank { "$kind:${randomHex(DEFAULT_ID_BYTES)}" }
        if (selected.isEmpty()) {
            return NoteReservationBatch(
                operationId = resolvedOperationId,
                leaseOwner = leaseOwner,
                leaseToken = "",
                leaseUntilMillis = 0L,
                reservationIds = emptyList(),
                reservations = emptyList()
            )
        }
        val leaseToken = randomHex(DEFAULT_ID_BYTES)
        val creates = selected.map { note ->
            val nullifier = requiredNullifier(note)
            val lookupKey = lookupKeyForNullifier(nullifier)
            InitialNoteReservationRecord(
                reservationId = "$resolvedOperationId:note:${lookupKey.take(20)}",
                operationId = resolvedOperationId,
                ownerKeyId = ownerKeyId,
                nullifierLookupKey = lookupKey,
                nullifierLookupKeyId = nullifierLookupKeyId,
                kind = kind,
                noteId = noteId(note),
                amount = note.note.amount.value.toString(),
                txHash = note.note.source?.txHash.orEmpty(),
                height = note.note.source?.height ?: 0L,
                sequence = 0L,
                metadata = metadata + mapOf(CLAIM_TOKEN_HASH_FIELD to sha256Hex(leaseToken.encodeToByteArray()))
            )
        }
        val created = store.createReservationBatch(creates)
        return NoteReservationBatch(
            operationId = resolvedOperationId,
            leaseOwner = leaseOwner,
            leaseToken = leaseToken,
            leaseUntilMillis = clockMillis() + leaseDurationMillis,
            reservationIds = created.map { it.reservationId },
            reservations = created
        )
    }

    public suspend fun preparePlanReservation(
        plan: TransferPlan,
        kind: String = KIND_TRANSFER,
        operationId: String = "",
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch {
        val batch = reservePlan(plan = plan, kind = kind, operationId = operationId, metadata = metadata)
        return markProvingOrRollback(batch)
    }

    public suspend fun prepareSpendableReservation(
        notes: List<SpendableNote>,
        kind: String,
        operationId: String = "",
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch {
        val batch = reserveSpendableNotes(notes = notes, kind = kind, operationId = operationId, metadata = metadata)
        return markProvingOrRollback(batch)
    }

    public suspend fun markProving(batch: NoteReservationBatch): NoteReservationBatch {
        if (batch.reservationIds.isEmpty()) return batch
        val now = clockMillis()
        val leaseUntil = now + leaseDurationMillis
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.RESERVED,
                    to = NoteReservationStatus.PROVING,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        leaseUntilMillis = leaseUntil,
                        lastHeartbeatAtMillis = now
                    )
                )
            }
        )
        return batch.copy(leaseUntilMillis = leaseUntil, reservations = reservations)
    }

    public suspend fun markProofReady(
        batch: NoteReservationBatch,
        payloadHash: String,
        signDocHash: String = "",
        txBytesHash: String = "",
        metadata: Map<String, String> = emptyMap(),
        successEvidence: NoteReservationProofReadyEvidence = NoteReservationProofReadyEvidence()
    ): NoteReservationBatch {
        require(payloadHash.isNotBlank()) { "payloadHash must not be blank" }
        requireOwnedLease(batch)
        val now = clockMillis()
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.PROVING,
                    to = NoteReservationStatus.PROOF_READY,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        leaseUntilMillis = now + leaseDurationMillis,
                        lastHeartbeatAtMillis = now,
                        payloadHash = payloadHash,
                        signDocHash = signDocHash,
                        txBytesHash = txBytesHash,
                        expectedOutputCommitment = successEvidence.expectedOutputCommitment,
                        expectedDisclosureDigest = successEvidence.expectedDisclosureDigest,
                        expectedRecipientHash = successEvidence.expectedRecipientHash,
                        expectedAmount = successEvidence.expectedAmount,
                        expectedAmountHash = successEvidence.expectedAmountHash,
                        expectedDenom = successEvidence.expectedDenom,
                        batchItemIndex = successEvidence.batchItemIndex,
                        batchItemIndexKnown = successEvidence.batchItemIndexKnown,
                        operationSuccessEvidenceRequired = successEvidence.operationSuccessEvidenceRequired,
                        metadata = metadata + mapOf(
                            "no_broadcast_attempt" to "true",
                            "operation_success_evidence_required" to
                                successEvidence.operationSuccessEvidenceRequired.toString()
                        )
                    )
                )
            }
        )
        return batch.copy(leaseUntilMillis = now + leaseDurationMillis, reservations = reservations)
    }

    public suspend fun markProofReadyBatch(entries: List<NoteReservationProofReadyBatchEntry>): List<NoteReservationRecord> {
        if (entries.isEmpty()) return emptyList()
        val transitions = entries.flatMap { entry ->
            require(entry.payloadHash.isNotBlank()) { "payloadHash must not be blank" }
            requireOwnedLease(entry.batch)
            val now = clockMillis()
            entry.batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.PROVING,
                    to = NoteReservationStatus.PROOF_READY,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = entry.batch.leaseToken,
                        leaseUntilMillis = now + leaseDurationMillis,
                        lastHeartbeatAtMillis = now,
                        payloadHash = entry.payloadHash,
                        signDocHash = entry.signDocHash,
                        txBytesHash = entry.txBytesHash,
                        expectedOutputCommitment = entry.successEvidence.expectedOutputCommitment,
                        expectedDisclosureDigest = entry.successEvidence.expectedDisclosureDigest,
                        expectedRecipientHash = entry.successEvidence.expectedRecipientHash,
                        expectedAmount = entry.successEvidence.expectedAmount,
                        expectedAmountHash = entry.successEvidence.expectedAmountHash,
                        expectedDenom = entry.successEvidence.expectedDenom,
                        batchItemIndex = entry.successEvidence.batchItemIndex,
                        batchItemIndexKnown = entry.successEvidence.batchItemIndexKnown,
                        operationSuccessEvidenceRequired = entry.successEvidence.operationSuccessEvidenceRequired,
                        metadata = entry.metadata + mapOf(
                            "no_broadcast_attempt" to "true",
                            "operation_success_evidence_required" to
                                entry.successEvidence.operationSuccessEvidenceRequired.toString()
                        )
                    )
                )
            }
        }
        return store.compareAndSetReservationStatusBatch(transitions)
    }

    public suspend fun recordRelayHandoff(
        batch: NoteReservationBatch,
        payloadHash: String,
        signDocHash: String = "",
        txBytesHash: String = "",
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch {
        require(payloadHash.isNotBlank()) { "payloadHash must not be blank" }
        val current = requireOwnedLease(batch)
        require(current.all { it.status == NoteReservationStatus.PROOF_READY }) {
            "Relay handoff requires all reservations to be ProofReady"
        }
        require(current.all { it.payloadHash == payloadHash }) {
            "Relay handoff payload hash does not match the ProofReady reservation"
        }
        require(current.all { !it.broadcastInFlight && it.broadcastAttemptCount == 0 }) {
            "Broadcast attempt already started; reconcile before relay handoff"
        }
        val now = clockMillis()
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.PROOF_READY,
                    to = NoteReservationStatus.PROOF_READY,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        leaseUntilMillis = batch.leaseUntilMillis,
                        lastHeartbeatAtMillis = now,
                        payloadHash = payloadHash,
                        signDocHash = signDocHash,
                        txBytesHash = txBytesHash,
                        metadata = metadata + mapOf(
                            "relay_handed_off" to "true",
                            "relay_handed_off_at" to now.toString(),
                            "no_broadcast_attempt" to "false"
                        )
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun renewLease(batch: NoteReservationBatch): NoteReservationBatch {
        val current = requireOwnedLease(batch)
        require(current.all { NoteReservationPolicy.isActive(it.status) }) {
            "Reservation lease cannot be renewed for an inactive status"
        }
        val now = clockMillis()
        val leaseUntil = now + leaseDurationMillis
        val reservations = current.map { record ->
            NoteReservationTransition(
                reservationId = record.reservationId,
                from = record.status,
                to = record.status,
                patch = NoteReservationPatch(
                    leaseOwner = leaseOwner,
                    leaseToken = batch.leaseToken,
                    leaseUntilMillis = leaseUntil,
                    lastHeartbeatAtMillis = now
                )
            )
        }.let { store.compareAndSetReservationStatusBatch(it) }
        return batch.copy(leaseUntilMillis = leaseUntil, reservations = reservations)
    }

    public suspend fun markBroadcastAttempting(
        batch: NoteReservationBatch,
        txHash: String = "",
        txBytesHash: String = "",
        signDocHash: String = "",
        reason: String = "external_broadcast_boundary_crossed"
    ): NoteReservationBatch {
        val current = requireOwnedLease(batch)
        require(current.all { it.status == NoteReservationStatus.PROOF_READY }) {
            "Broadcast attempt requires all reservations to be ProofReady"
        }
        val now = clockMillis()
        val reservations = current.map { record ->
            NoteReservationTransition(
                reservationId = record.reservationId,
                from = NoteReservationStatus.PROOF_READY,
                to = NoteReservationStatus.PROOF_READY,
                patch = NoteReservationPatch(
                    leaseOwner = leaseOwner,
                    leaseToken = batch.leaseToken,
                    leaseUntilMillis = record.leaseUntilMillis,
                    lastHeartbeatAtMillis = now,
                    submittedTxHash = txHash,
                    txBytesHash = txBytesHash,
                    signDocHash = signDocHash,
                    broadcastAttemptCount = record.broadcastAttemptCount + 1,
                    broadcastInFlight = true,
                    metadata = mapOf(
                        "broadcast_attempt_started_at" to now.toString(),
                        "broadcast_attempt_reason" to reason,
                        "no_broadcast_attempt" to "false"
                    )
                )
            )
        }.let { store.compareAndSetReservationStatusBatch(it) }
        return batch.copy(reservations = reservations)
    }

    public suspend fun markSubmitted(
        batch: NoteReservationBatch,
        txHash: String,
        txBytesHash: String = "",
        signDocHash: String = ""
    ): NoteReservationBatch {
        require(txHash.isNotBlank()) { "txHash must not be blank" }
        requireOwnedLease(batch)
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.PROOF_READY,
                    to = NoteReservationStatus.SUBMITTED,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        submittedTxHash = txHash,
                        txBytesHash = txBytesHash,
                        signDocHash = signDocHash,
                        broadcastInFlight = false,
                        metadata = mapOf("no_broadcast_attempt" to "false")
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun markUnknown(
        batch: NoteReservationBatch,
        error: String,
        from: NoteReservationStatus = NoteReservationStatus.PROOF_READY,
        txHash: String = "",
        txBytesHash: String = "",
        signDocHash: String = ""
    ): NoteReservationBatch {
        require(from == NoteReservationStatus.PROOF_READY || from == NoteReservationStatus.SUBMITTED) {
            "markUnknown requires ProofReady or Submitted status"
        }
        require(txHash.isNotBlank() || txBytesHash.isNotBlank() || signDocHash.isNotBlank()) {
            "markUnknown requires tx hash, tx bytes hash, or sign doc hash; use markManualReview for ambiguous broadcast results"
        }
        requireOwnedLease(batch)
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = from,
                    to = NoteReservationStatus.UNKNOWN,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        submittedTxHash = txHash,
                        txBytesHash = txBytesHash,
                        signDocHash = signDocHash,
                        broadcastInFlight = false,
                        lastBroadcastError = error,
                        metadata = mapOf(
                            "no_broadcast_attempt" to "false",
                            "reconcile_reason" to "sdk_broadcast_result_unknown"
                        )
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun markBroadcastRejected(batch: NoteReservationBatch, error: String): NoteReservationBatch {
        requireOwnedLease(batch)
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.PROOF_READY,
                    to = NoteReservationStatus.REPLAN_REQUIRED,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        broadcastInFlight = false,
                        lastBroadcastError = error,
                        metadata = mapOf(
                            "wallet_rejected_before_broadcast" to "true",
                            "no_broadcast_attempt" to "true",
                            "proof_discarded" to "true",
                            "reconcile_reason" to "wallet_rejected_before_broadcast"
                        )
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun markReplanRequired(
        batch: NoteReservationBatch,
        error: String = "",
        from: NoteReservationStatus? = null,
        evidence: NoteReservationReplanEvidence = NoteReservationReplanEvidence(),
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch {
        val current = batch.reservationIds.map { reservationId -> store.getReservation(reservationId) }
        val now = clockMillis()
        val reservations = store.compareAndSetReservationStatusBatch(
            current.map { record ->
                val sourceStatus = from ?: record.status
                require(record.status == sourceStatus) {
                    "Reservation compare-and-set failed for ${record.reservationId}: expected $sourceStatus, got ${record.status}"
                }
                NoteReservationTransition(
                    reservationId = record.reservationId,
                    from = sourceStatus,
                    to = NoteReservationStatus.REPLAN_REQUIRED,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        lastHeartbeatAtMillis = now,
                        lastBroadcastError = error,
                        metadata = metadata + replanEvidenceMetadata(evidence)
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun markManualReview(
        batch: NoteReservationBatch,
        error: String = "",
        metadata: Map<String, String> = emptyMap()
    ): NoteReservationBatch {
        val current = batch.reservationIds.map { reservationId -> store.getReservation(reservationId) }
        val now = clockMillis()
        val reservations = store.compareAndSetReservationStatusBatch(
            current.map { record ->
                NoteReservationTransition(
                    reservationId = record.reservationId,
                    from = record.status,
                    to = NoteReservationStatus.MANUAL_REVIEW,
                    patch = NoteReservationPatch(
                        leaseOwner = leaseOwner,
                        leaseToken = batch.leaseToken,
                        lastHeartbeatAtMillis = now,
                        broadcastInFlight = false,
                        lastBroadcastError = error,
                        metadata = metadata + mapOf("reconcile_reason" to "manual_review_required")
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun resolveManualReview(
        batch: NoteReservationBatch,
        resolution: NoteReservationManualReviewResolution
    ): NoteReservationBatch {
        val reservations = store.compareAndSetReservationStatusBatch(
            batch.reservationIds.map { reservationId ->
                NoteReservationTransition(
                    reservationId = reservationId,
                    from = NoteReservationStatus.MANUAL_REVIEW,
                    to = resolution.target,
                    patch = NoteReservationPatch(
                        leaseOwner = "",
                        leaseToken = "",
                        leaseUntilMillis = 0L,
                        broadcastInFlight = false,
                        metadata = resolution.metadata + mapOf(
                            "operator_approved" to "true",
                            "operator_id" to resolution.operatorId,
                            "operator_approval_reference" to resolution.approvalReference,
                            "manual_review_resolution_reason" to resolution.reason
                        )
                    )
                )
            }
        )
        return batch.copy(reservations = reservations)
    }

    public suspend fun releaseReservedOrProving(batch: NoteReservationBatch): List<NoteReservationRecord> =
        store.releaseReservationBatch(
            reservationIds = batch.reservationIds,
            ownerKeyId = ownerKeyId,
            leaseOwner = leaseOwner,
            leaseToken = batch.leaseToken
        )

    public suspend fun reconcileSpentNotes(notes: List<StoredNote>): List<NoteReservationRecord> {
        val spent = notes
            .filter { it.nullifier != null }
            .map { note ->
                SpentReservationEvidence(
                    lookupKey = lookupKeyForStoredNote(note),
                    txHash = note.source?.txHash.orEmpty(),
                    height = note.source?.height ?: 0L
                )
            }
            .distinctBy { it.lookupKey }
        return store.reconcileSpentByLookupKeys(ownerKeyId, spent)
    }

    public fun lookupKeyForNullifier(nullifier: Bytes32): String =
        hmacSha256Hex(nullifierLookupIndexKey, nullifier.toByteArray())

    public fun lookupKeyForNullifierHex(nullifierHex: String): String =
        lookupKeyForNullifier(Bytes32.fromHex(nullifierHex))

    public fun hashRecipient(recipient: String, shieldedPrefix: String? = null): String {
        val decoded = ShieldedAddressCodec.decode(recipient.trim())
        require(shieldedPrefix == null || decoded.prefix == shieldedPrefix) {
            "recipient must use shielded prefix $shieldedPrefix"
        }
        return sha256Hex(decoded.encoded.encodeToByteArray())
    }

    public fun hashAmount(denom: String, amount: BaseUnits): String = hashAmount(denom, amount.value)

    public fun hashAmount(denom: String, amount: BigInteger): String {
        val normalizedDenom = denom.trim()
        require(denom == normalizedDenom && DENOM_REGEX.matches(normalizedDenom)) {
            "denom must be a valid Cosmos SDK denomination"
        }
        require(amount >= BigInteger.ZERO && amount <= MAX_UINT64) { "amount must be within uint64 range" }
        return sha256Hex("$normalizedDenom:$amount".encodeToByteArray())
    }

    public fun heartbeatIntervalMillis(
        minIntervalMillis: Long = 100L,
        maxIntervalMillis: Long = DEFAULT_HEARTBEAT_INTERVAL_MILLIS,
        leaseUntilMillis: Long = 0L
    ): Long {
        val remainingMillis = leaseUntilMillis.takeIf { it > 0L }?.minus(clockMillis()) ?: 0L
        val windows = listOf(leaseDurationMillis, remainingMillis).filter { it > 0L }
        val budgetMillis = windows.minOrNull() ?: leaseDurationMillis
        val interval = maxOf(1L, budgetMillis / 3L)
        val safeMinimum = minOf(maxOf(1L, minIntervalMillis), interval)
        return minOf(maxOf(1L, maxIntervalMillis), maxOf(safeMinimum, interval))
    }

    private suspend fun markProvingOrRollback(batch: NoteReservationBatch): NoteReservationBatch {
        return try {
            markProving(batch)
        } catch (error: Throwable) {
            runCatching { releaseReservedOrProving(batch) }
                .recoverCatching {
                    markManualReview(
                        batch = batch,
                        error = it.message.orEmpty(),
                        metadata = mapOf("reconcile_reason" to "rollback_failed")
                    )
                }
            throw error
        }
    }

    private suspend fun requireOwnedLease(batch: NoteReservationBatch): List<NoteReservationRecord> {
        val now = clockMillis()
        return batch.reservationIds.map { reservationId ->
            val record = store.getReservation(reservationId)
            require(record.ownerKeyId == ownerKeyId) { "Reservation owner mismatch" }
            require(record.leaseOwner == leaseOwner && record.leaseToken == batch.leaseToken) {
                "Reservation lease token mismatch"
            }
            require(record.leaseUntilMillis > now) { "Reservation lease expired" }
            record
        }
    }

    private suspend fun <T> List<T>.filterAvailable(lookupKey: suspend (T) -> String): List<T> {
        val result = mutableListOf<T>()
        for (note in this) {
            val blockers = store.findReservationsByLookupKey(ownerKeyId, lookupKey(note))
            val blocked = blockers.any { reservation ->
                NoteReservationPolicy.isActive(reservation.status) ||
                    reservation.status == NoteReservationStatus.CONFIRMED_SPENT
            }
            if (!blocked) result += note
        }
        return result
    }

    private fun lookupKeyForStoredNote(note: StoredNote): String {
        val nullifier = requireNotNull(note.nullifier) { "Stored note must have a nullifier to reserve it" }
        return lookupKeyForNullifier(nullifier)
    }

    private fun lookupKeyForSpendableNote(note: SpendableNote): String =
        lookupKeyForNullifier(requiredNullifier(note))

    private fun noteId(note: SpendableNote): String =
        "nullifier:${requiredNullifier(note).toHex()}"

    private fun requiredNullifier(note: SpendableNote): Bytes32 =
        requireNotNull(note.nullifier) { "Spendable note must have a nullifier to reserve it" }

    public companion object {
        public const val DEFAULT_LEASE_DURATION_MILLIS: Long = 15L * 60L * 1_000L
        public const val DEFAULT_HEARTBEAT_INTERVAL_MILLIS: Long = 60L * 1_000L
        public const val DEFAULT_LOOKUP_KEY_ID: String = "hmac-sha256:v1"
        public const val KIND_TRANSFER: String = "transfer"
        public const val KIND_BATCH_TRANSFER: String = "batch-transfer"
        public const val KIND_WITHDRAW: String = "withdraw"
        public const val KIND_RELAY_WITHDRAW: String = "relay-withdraw"
        public const val CLAIM_TOKEN_HASH_FIELD: String = "reservation_claim_token_hash"
        private const val DEFAULT_ID_BYTES = 16
        private val random = SecureRandom()
        private val DENOM_REGEX = Regex("^[A-Za-z][A-Za-z0-9/:._-]{2,127}$")
        private val MAX_UINT64 = BigInteger("18446744073709551615")

        public fun hmacSha256Hex(key: ByteArray, value: ByteArray): String {
            require(key.isNotEmpty()) { "index key is required" }
            require(value.isNotEmpty()) { "nullifier is required" }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return Hex.encode(mac.doFinal(value))
        }

        public fun sha256Hex(value: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256")
            return Hex.encode(digest.digest(value))
        }

        public fun randomHex(size: Int): String {
            require(size > 0) { "random size must be positive" }
            return Hex.encode(ByteArray(size).also(random::nextBytes))
        }
    }
}

private fun replanEvidenceMetadata(evidence: NoteReservationReplanEvidence): Map<String, String> =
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
