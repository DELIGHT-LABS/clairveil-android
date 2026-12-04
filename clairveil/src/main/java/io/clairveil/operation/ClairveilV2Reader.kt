package io.clairveil.operation

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.note.NoteSource
import io.clairveil.core.note.matchesAssetId
import io.clairveil.core.note.v2.V2NoteRecovery
import io.clairveil.core.note.v2.V2NoteRecoveryProvider
import io.clairveil.core.note.withResolvedAssetId
import io.clairveil.core.query.ClairveilV2ReadQueries
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.query.PrivacyBlockSource
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeSource
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.core.scan.NoteScanResult
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanPageAccumulator
import io.clairveil.core.scan.PrivacyScanValidationStateV2
import io.clairveil.core.scan.RecoveredNote
import io.clairveil.core.scan.asValidatedAfter
import io.clairveil.core.types.Bytes32
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.ClairveilNoteStoreScanCommit
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.PrivacyScanVersion
import io.clairveil.storage.StoredNote
import io.clairveil.storage.VersionedPrivacyScanStore
import java.util.concurrent.CancellationException

/** Shared Cosmos/EVM V2 read runtime. Deliberately does not expose legacy proof/transaction builders. */
public class ClairveilV2Reader(
    private val trust: V2RuntimeTrust,
    private val api: ClairveilV2ReadQueries,
    private val noteStore: ClairveilNoteStore,
    private val recovery: V2NoteRecoveryProvider,
    private val runtime: V2RuntimeSource,
    private val reservationManager: ClairveilNoteReservationManager? = null,
    private val pool: String = "privacy"
) {
    init { require(pool.isNotBlank()) }

    public suspend fun getRuntime(): V2RuntimeSnapshot = runtime.load().also {
        require(
            it.trust.chainId == trust.chainId && it.trust.networkNonce == trust.networkNonce &&
                it.trust.initialHeight == trust.initialHeight && it.trust.circuitIdentity == trust.circuitIdentity
        ) { "Runtime source changed trusted network" }
    }

    public suspend fun inventory(material: PrivacyMaterial, assetId: AssetId? = null): PrivacyNoteInventory {
        material.requireOpen()
        val snapshot = getRuntime()
        bind(material)
        val version = checkedVersion(snapshot)
        val checkpoint = version?.checkpoint ?: noteStore.readPrivacyScanCheckpoint(trust.chainId)
        require((checkpoint.cursor?.height ?: 0) <= snapshot.stateHeight) { "Query source is behind the stored cursor" }
        val tracked = noteStore.listTracked().filter { assetId == null || it.note.matchesAssetId(assetId) }
        val evidence = HashMap<Bytes32, NullifierStatus>()
        // Planning must not publish a late used:false into the scanner's inventory.
        statuses(tracked, emptySet(), snapshot.stateHeight, evidence)
        val rows = assessNotes(assetId, snapshot.stateHeight, evidence)
        requireCanonicalSnapshot(snapshot)
        material.requireOpen()
        requireCurrent(version?.revision, checkpoint.cursor)
        reservationManager?.reconcileSpentNotes(rows.tracked.filter { it.state == NoteSpendState.SPENT && evidence[it.nullifier]?.used == true })
        material.requireOpen()
        return PrivacyNoteInventory(rows.tracked, rows.tracked.filter { it.state == NoteSpendState.VERIFIED_UNSPENT && rows.blocked?.containsKey(it.commitment) != true })
    }

    /** Discover and verify notes in one pass. No second "latest" inventory read or cached unspent claim. */
    internal suspend fun refreshBalance(material: PrivacyMaterial, asset: AssetId, maxPages: Int): PrivacyBalanceSnapshot {
        require(maxPages > 0)
        material.requireOpen()
        val snapshot = getRuntime()
        val pass = scan(material, snapshot, maxPages, 200, 200, 4L * 1024 * 1024, collectDelta = false)
        val rows = assessNotes(asset, snapshot.stateHeight, pass.evidence)
        requireCurrent(pass.revision, pass.cursor)
        val reserved = rows.blocked?.let { blocked ->
            rows.tracked.fold(BaseUnits.ZERO) { sum, row ->
                if (row.state == NoteSpendState.VERIFIED_UNSPENT && row.commitment in blocked) sum + row.note.amount else sum
            }
        }
        material.requireOpen()
        return PrivacyBalanceSnapshot(asset, snapshot, pass.cursor, !pass.progress.hasMore, rows.tracked, reserved, rows.blocked?.keys, pass.scope)
    }

    private class AssessedNotes(val tracked: List<StoredNote>, val blocked: Map<Bytes32, NoteReservationStatus>?)

    private suspend fun assessNotes(asset: AssetId?, height: Long, evidence: Map<Bytes32, NullifierStatus>): AssessedNotes {
        val rows = rowsWithEvidence(asset, height, evidence)
        val blocked = reservationManager?.blockedStoredNotes(rows.filter { it.state == NoteSpendState.VERIFIED_UNSPENT })
        // A locally confirmed spend contradicting a node's used:false is not available or merely reserved.
        val reconciled = if (blocked.isNullOrEmpty()) {
            rows
        } else {
            rows.map {
                if (blocked[it.commitment] == NoteReservationStatus.CONFIRMED_SPENT) it.copy(state = NoteSpendState.UNKNOWN) else it
            }
        }
        return AssessedNotes(reconciled, blocked)
    }

    private suspend fun rowsWithEvidence(asset: AssetId?, height: Long, evidence: Map<Bytes32, NullifierStatus>): List<StoredNote> =
        noteStore.listTracked().filter { asset == null || it.note.matchesAssetId(asset) }.map { row ->
            require((row.source?.height ?: 0) <= height && (row.spentAtHeightOrBlock ?: 0) <= height) { "Note store advanced beyond the query height" }
            val status = evidence[row.nullifier]
            val state = when {
                row.state == NoteSpendState.SPENT && status?.verifiedUnspent == true -> NoteSpendState.UNKNOWN
                status?.used == true -> NoteSpendState.SPENT
                status?.verifiedUnspent == true -> NoteSpendState.VERIFIED_UNSPENT
                else -> NoteSpendState.UNKNOWN
            }
            row.copy(state = state, note = if (asset == null) row.note else row.note.withResolvedAssetId(asset))
        }

    /** Commits complete notes and partial-event checkpoints atomically; call again when hasMore is true. */
    public suspend fun synchronize(material: PrivacyMaterial, maxPages: Int = 1000, outputLimit: Int = 200, eventLimit: Int = 200, maxEncodedBytes: Long = 4L * 1024 * 1024): PrivacyScanProgress {
        require(maxPages > 0 && outputLimit > 0 && eventLimit > 0 && maxEncodedBytes > 0)
        material.requireOpen()
        return scan(material, getRuntime(), maxPages, outputLimit, eventLimit, maxEncodedBytes, collectDelta = true).progress
    }

    private class ScanPass(
        val progress: PrivacyScanProgress,
        val cursor: PrivacyScanCursorV1,
        val evidence: Map<Bytes32, NullifierStatus>,
        val revision: Long?,
        val scope: PrivacyNoteScope
    )

    private suspend fun requireCurrent(revision: Long?, cursor: PrivacyScanCursorV1?) {
        val store = noteStore as? VersionedPrivacyScanStore
        check(if (store != null) store.readScanVersion(trust.chainId).revision == revision else noteStore.getPrivacyScanCursor(trust.chainId) == cursor) {
            "Wallet checkpoint changed; refresh again"
        }
    }

    private suspend fun requireCanonicalSnapshot(snapshot: V2RuntimeSnapshot) {
        val pin = snapshot.block ?: return
        val canonical = (api as? PrivacyBlockSource)?.blockId(pin.height)
            ?: throw ClairveilException(ClairveilErrorCode.QUERY_UNAVAILABLE, "Snapshot block identity is unavailable")
        if (canonical != pin) {
            throw ClairveilException(ClairveilErrorCode.INVALID_CURSOR, "Snapshot block changed; retry from a verified checkpoint")
        }
    }

    /** Point reads must not treat a forked/migrated local checkpoint as a valid source of companion notes. */
    internal suspend fun verifyHelperCheckpoint(material: PrivacyMaterial, snapshot: V2RuntimeSnapshot) {
        material.requireOpen()
        bind(material)
        val version = checkedVersion(snapshot)
        val checkpoint = version?.checkpoint ?: noteStore.readPrivacyScanCheckpoint(trust.chainId)
        require((checkpoint.cursor?.height ?: 0L) <= snapshot.stateHeight) { "Query source is behind the stored cursor" }
    }

    private suspend fun checkedVersion(snapshot: V2RuntimeSnapshot): PrivacyScanVersion? {
        val version = (noteStore as? VersionedPrivacyScanStore)?.readScanVersion(trust.chainId) ?: return null
        require(snapshot.stateHeight >= version.observedHeight) { "Query source is behind the last balance observation" }
        if (version.checkpoint.cursor != null && version.block == null && snapshot.block != null) {
            throw ClairveilException(ClairveilErrorCode.STORAGE_MIGRATION_REQUIRED, "Restore from a verified checkpoint before adopting a block anchor")
        }
        version.block?.let { previous ->
            val current = snapshot.block ?: throw ClairveilException(ClairveilErrorCode.QUERY_UNAVAILABLE, "Current block identity unavailable")
            val historical = if (previous.height == current.height) {
                current
            } else {
                (api as? PrivacyBlockSource)?.blockId(previous.height)
                    ?: throw ClairveilException(ClairveilErrorCode.QUERY_UNAVAILABLE, "Checkpoint block unavailable; try an archival source")
            }
            if (historical != previous) throw ClairveilException(ClairveilErrorCode.INVALID_CURSOR, "Checkpoint is on a different block; rescan from a verified ancestor")
        }
        return version
    }

    private suspend fun scan(material: PrivacyMaterial, snapshot: V2RuntimeSnapshot, maxPages: Int, outputLimit: Int, eventLimit: Int, maxEncodedBytes: Long, collectDelta: Boolean): ScanPass {
        val scope = bind(material)
        val version = checkedVersion(snapshot)
        var revision = version?.revision
        val checkpoint = version?.checkpoint ?: noteStore.readPrivacyScanCheckpoint(trust.chainId)
        require((checkpoint.cursor == null) == (checkpoint.validation == null)) { "V2 cursor and validation checkpoint must be stored together" }
        var persisted = checkpoint.cursor
        var cursor = (persisted ?: PrivacyScanCursorV1(trust.chainId, height = trust.initialHeight - 1)).copy(
            outputLimit = outputLimit,
            eventLimit = eventLimit,
            maxEncodedBytes = maxEncodedBytes,
            eventTypes = emptyList()
        )
        require(cursor.chainId == trust.chainId && cursor.height in (trust.initialHeight - 1)..snapshot.stateHeight) { "Cursor is outside the trusted runtime" }
        val validation = checkpoint.validation?.let(PrivacyScanValidationStateV2::restore) ?: PrivacyScanValidationStateV2()
        val accumulator = PrivacyScanPageAccumulator()
        checkpoint.validation?.let { accumulator.restoreV2(it, cursor) }
        val recovered = mutableListOf<RecoveredNote>()
        val spent = linkedSetOf<Bytes32>()
        var eventCount = 0
        var latest = 0L
        val evidence = HashMap<Bytes32, NullifierStatus>()
        repeat(maxPages) { index ->
            val page = api.getPrivacyScanAtHeight(cursor, snapshot.stateHeight).asValidatedAfter(cursor, validation, ClairveilNoteFormat.AUDIT_V2)
            require(page.nextCursor.height <= snapshot.stateHeight && page.summaries.all { it.height <= snapshot.stateHeight }) { "Scan escaped its snapshot" }
            val completed = accumulator.acceptV2(page)
            val stored = mutableListOf<StoredNote>()
            val pageSpent = linkedSetOf<Bytes32>()
            completed.forEach { event ->
                val summary = event.summary
                eventCount++
                pageSpent += summary.nullifiers
                latest = maxOf(latest, summary.height)
                event.outputs.forEach outputLoop@{ output ->
                    val kind = if (summary.eventType == "deposit") V2EnvelopeKind.DEPOSIT_NOTE else V2EnvelopeKind.TRANSFER_NOTE
                    val envelope = V2EncryptedEnvelope.decode(if (kind == V2EnvelopeKind.DEPOSIT_NOTE) output.encryptedNote else output.ciphertext, kind)
                    val commitment = requireNotNull(output.commitment)
                    val note = recovery.recover(V2NoteRecovery(envelope, output.viewTag), material, commitment, output.outputIndex, null) ?: return@outputLoop
                    // Validate provider output independently before it can affect local balances.
                    val identity = note.verifiedIdentity()
                    require(identity.commitment == commitment && note.recipient.encoded == material.shieldedAddress.encoded) { "Recovery provider returned an unrelated note" }
                    val source = NoteSource(summary.height, summary.txHash.takeIf { it.isNotEmpty() }?.let { "0x${Hex.encode(it)}" })
                    val sourced = note.withMetadata(origin = source)
                    stored += StoredNote(trust.chainId, commitment, sourced, nullifier = identity.nullifier, source = source, format = ClairveilNoteFormat.AUDIT_V2)
                    if (collectDelta) recovered += RecoveredNote(sourced, commitment, source)
                }
            }
            spent += pageSpent
            // Old rows were checked at this same height on the first page. Later pages only add new notes/spends.
            val candidates = if (index == 0) noteStore.listTracked() + stored else stored
            for (nullifier in pageSpent) if (nullifier in evidence) evidence[nullifier] = NullifierStatus.spent(nullifier)
            val update = ClairveilNoteStoreScanCommit(
                chainId = trust.chainId,
                notes = stored,
                spentNullifiers = pageSpent.toList(),
                nullifierStatuses = statuses(candidates, spent, snapshot.stateHeight, evidence),
                privacyScanCursor = page.nextCursor,
                expectedPrivacyCursor = persisted,
                privacyScanValidationState = accumulator.snapshot(validation),
                scope = scope
            )
            requireCanonicalSnapshot(snapshot)
            material.requireOpen()
            if (noteStore is VersionedPrivacyScanStore) {
                revision = noteStore.commitScanAt(update, requireNotNull(revision), snapshot.stateHeight, snapshot.block)
            } else {
                noteStore.commitScan(update)
            }
            reconcile(evidence)
            if (!page.hasMore || index + 1 == maxPages) {
                val progress = PrivacyScanProgress(NoteScanResult(recovered, if (collectDelta) spent.toList() else emptyList(), latest), eventCount, index + 1, page.nextCursor.height, page.hasMore)
                return ScanPass(progress, page.nextCursor, evidence, revision, scope)
            }
            persisted = page.nextCursor
            cursor = page.nextCursor
        }
        error("Unreachable scan page budget")
    }

    private suspend fun bind(material: PrivacyMaterial): PrivacyNoteScope = PrivacyNoteScope.auditV2(trust.chainId, pool, material.shieldedAddress.encoded, trust.networkNonce).also {
        noteStore.bindScope(it)
    }

    private suspend fun statuses(notes: List<StoredNote>, spent: Set<Bytes32>, height: Long, evidence: MutableMap<Bytes32, NullifierStatus> = HashMap()): List<NullifierStatus> {
        val nullifiers = notes.mapNotNull { it.nullifier }.distinct()
        if (nullifiers.isEmpty()) return emptyList()
        // This map never outlives this pinned scan (or standalone inventory call).
        val missing = nullifiers.filter { it !in evidence && it !in spent }
        if (missing.isNotEmpty()) {
            val results = try { api.checkNullifiersAtHeight(missing, height) } catch (error: Exception) {
                if (error is CancellationException) throw error
                emptyList()
            }
            val requested = missing.toHashSet()
            val grouped = if (results.all { it.nullifier in requested }) results.groupBy { it.nullifier } else emptyMap()
            missing.forEach { evidence[it] = grouped[it]?.singleOrNull() ?: NullifierStatus.unknown(it) }
        }
        return nullifiers.map { if (it in spent) NullifierStatus.spent(it).also { status -> evidence[it] = status } else evidence.getValue(it) }
    }

    private suspend fun reconcile(evidence: Map<Bytes32, NullifierStatus>) {
        reservationManager?.reconcileSpentNotes(noteStore.listTracked().filter { it.state == NoteSpendState.SPENT && evidence[it.nullifier]?.used == true })
    }
}
