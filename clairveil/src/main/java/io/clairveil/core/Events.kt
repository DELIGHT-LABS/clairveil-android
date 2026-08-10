package io.clairveil.core

import java.math.BigInteger

public data class ScanCursor(
    public val chainId: String,
    public val heightOrBlock: Long = 0,
    public val pageToken: String? = null,
    public val limit: Int? = null,
    public val sequence: Long = 0,
    public val eventTypes: List<String> = emptyList()
) {
    init {
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor chain id must not be blank"
        }
        clairveilRequire(heightOrBlock >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor height/block must be non-negative"
        }
        clairveilRequire(limit == null || limit > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor limit must be positive"
        }
        clairveilRequire(sequence >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor sequence must be non-negative"
        }
        clairveilRequire(eventTypes.none { it.isBlank() }, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor event types must not contain blank values"
        }
    }
}

public data class PrivacyScanCursorV1(
    public val chainId: String,
    public val height: Long = 0,
    public val globalSequence: Long = 0,
    public val outputIndex: Int = 0,
    public val outputLimit: Int? = null,
    public val eventLimit: Int? = null,
    public val maxEncodedBytes: Long? = null,
    public val eventTypes: List<String> = emptyList()
) {
    init {
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor chain id must not be blank"
        }
        clairveilRequire(height >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor height must be non-negative"
        }
        clairveilRequire(globalSequence >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor global sequence must be non-negative"
        }
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan cursor output index must be non-negative"
        }
        clairveilRequire(outputLimit == null || outputLimit > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan output limit must be positive"
        }
        clairveilRequire(eventLimit == null || eventLimit > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan event limit must be positive"
        }
        clairveilRequire(maxEncodedBytes == null || maxEncodedBytes > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan byte limit must be positive"
        }
        clairveilRequire(eventTypes.none { it.isBlank() }, ClairveilErrorCode.INVALID_CURSOR) {
            "Privacy scan event types must not contain blank values"
        }
    }

    public fun advancesFrom(previous: PrivacyScanCursorV1): Boolean =
        height > previous.height ||
            (height == previous.height && globalSequence > previous.globalSequence) ||
            (height == previous.height && globalSequence == previous.globalSequence && outputIndex > previous.outputIndex)

    internal fun compareTo(other: PrivacyScanCursorV1): Int =
        when {
            height != other.height -> height.compareTo(other.height)
            globalSequence != other.globalSequence -> globalSequence.compareTo(other.globalSequence)
            else -> outputIndex.compareTo(other.outputIndex)
        }
}

public sealed class NormalizedPrivacyEvent {
    public abstract val heightOrBlock: Long
    public abstract val txHash: String

    public data class Deposit(
        override val heightOrBlock: Long,
        override val txHash: String,
        public val commitment: Bytes32,
        public val encryptedNote: EncryptedNote
    ) : NormalizedPrivacyEvent()

    public data class ShieldedTransfer(
        override val heightOrBlock: Long,
        override val txHash: String,
        public val commitments: List<Bytes32>,
        public val encryptedNotes: List<EncryptedNote>,
        public val nullifiers: List<Bytes32>,
        public val userPrivacyPolicy: Int = 0,
        public val userDisclosureMode: Int = 0,
        public val preparedUserDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val preparedAuditDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val preparedSelfViewDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val userDisclosure: DisclosurePayload? = null,
        public val auditDisclosure: DisclosurePayload? = null
    ) : NormalizedPrivacyEvent()

    public data class BatchTransfer(
        override val heightOrBlock: Long,
        override val txHash: String,
        public val nullifiers: List<Bytes32>,
        public val outputs: List<BatchTransferScanOutput>,
        public val auditKeyId: String = "",
        public val auditKeyEpoch: Long = 0,
        public val auditTargetPubKey: ByteArray = ByteArray(0),
        public val effectId: ByteArray = ByteArray(0)
    ) : NormalizedPrivacyEvent()
}

public data class BatchTransferScanOutput(
    public val outputIndex: Int,
    public val messageOutput: BatchTransferMessageOutput,
    public val leafIndex: Long? = null,
    public val leafIndexFound: Boolean = false
)

public data class PrivacyScanSummaryV2(
    public val globalSequence: Long,
    public val height: Long,
    public val txHash: ByteArray = ByteArray(0),
    public val eventType: String,
    public val nullifiers: List<Bytes32> = emptyList(),
    public val outputCount: Int = 0,
    public val circuitSetId: String = "",
    public val payloadVersion: String = "",
    public val scanSchemaVersion: String = ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION,
    public val auditKeyId: String = "",
    public val auditKeyEpoch: Long = 0,
    public val auditTargetPubKey: ByteArray = ByteArray(0),
    public val effectId: ByteArray = ByteArray(0)
) {
    init {
        clairveilRequire(globalSequence >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary sequence must be non-negative"
        }
        clairveilRequire(height >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary height must be non-negative"
        }
        clairveilRequire(eventType.isNotBlank(), ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary event type must not be blank"
        }
        clairveilRequire(outputCount >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary output count must be non-negative"
        }
        clairveilRequire(scanSchemaVersion == ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan schema version $scanSchemaVersion"
        }
    }
}

public data class PrivacyScanOutputV2(
    public val globalSequence: Long,
    public val height: Long,
    public val outputIndex: Int,
    public val effectId: ByteArray = ByteArray(0),
    public val commitment: Bytes32? = null,
    public val ciphertext: ByteArray = ByteArray(0),
    public val encryptedNote: ByteArray = ByteArray(0),
    public val viewTag: ByteArray = ByteArray(0),
    public val leafIndex: Long? = null,
    public val leafIndexFound: Boolean = false,
    public val userPrivacyPolicy: Int = 0,
    public val userDisclosureMode: String = "",
    public val userDisclosureDigest: ByteArray = ByteArray(0),
    public val userDisclosureTargetPubKey: ByteArray = ByteArray(0),
    public val userDisclosurePayload: ByteArray = ByteArray(0),
    public val fullDisclosureDigest: ByteArray = ByteArray(0),
    public val auditDisclosurePayload: ByteArray = ByteArray(0),
    public val selfViewDisclosurePayload: ByteArray = ByteArray(0),
    public val circuitSetId: String = "",
    public val payloadVersion: String = "",
    public val scanSchemaVersion: String = ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION,
    public val auditKeyId: String = "",
    public val auditKeyEpoch: Long = 0,
    public val auditTargetPubKey: ByteArray = ByteArray(0),
    public val txHash: ByteArray = ByteArray(0),
    public val eventType: String
) {
    init {
        clairveilRequire(globalSequence >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output sequence must be non-negative"
        }
        clairveilRequire(height >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output height must be non-negative"
        }
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output index must be non-negative"
        }
        clairveilRequire(viewTag.isEmpty() || viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output view tag must be ${ClairveilProtocol.VIEW_TAG_LENGTH} bytes"
        }
        clairveilRequire(eventType.isNotBlank(), ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output event type must not be blank"
        }
        clairveilRequire(scanSchemaVersion == ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan schema version $scanSchemaVersion"
        }
    }
}

public data class PrivacyScanPageV2(
    public val summaries: List<PrivacyScanSummaryV2>,
    public val outputs: List<PrivacyScanOutputV2>,
    public val nextCursor: PrivacyScanCursorV1,
    public val hasMore: Boolean,
    public val outputLimit: Int = 0,
    public val eventLimit: Int = 0,
    public val maxEncodedBytes: Long = 0,
    public val scannedEventCount: Int = 0,
    public val encodedBytes: Long = 0,
    public val scanSchemaVersion: String = ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION
) {
    init {
        clairveilRequire(scanSchemaVersion == ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan schema version $scanSchemaVersion"
        }
        clairveilRequire(outputLimit >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output limit must be non-negative"
        }
        clairveilRequire(eventLimit >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan event limit must be non-negative"
        }
        clairveilRequire(scannedEventCount >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan scanned event count must be non-negative"
        }
        clairveilRequire(maxEncodedBytes >= 0 && encodedBytes >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan byte counters must be non-negative"
        }
    }
}

public data class PrivacyScanBatchSelfViewStateEntryV2(
    public val eventKey: String,
    public val selfViewEnabled: Boolean
) {
    init {
        requirePrivacyScanValidationEventKey(eventKey)
    }
}

public data class PrivacyScanValidationStateSnapshotV2(
    public val version: String = PrivacyScanValidationStateV2.VERSION,
    public val batchSelfViewByEvent: List<PrivacyScanBatchSelfViewStateEntryV2> = emptyList()
) {
    init {
        clairveilRequire(version == PrivacyScanValidationStateV2.VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan validation state version $version"
        }
        clairveilRequire(
            batchSelfViewByEvent.map { it.eventKey }.distinct().size == batchSelfViewByEvent.size,
            ClairveilErrorCode.INVALID_CURSOR
        ) {
            "Privacy scan validation state contains duplicate event keys"
        }
    }
}

public class PrivacyScanValidationStateV2 private constructor(
    private val batchSelfViewByEventMutable: LinkedHashMap<String, Boolean>
) {
    public constructor() : this(LinkedHashMap())

    public val batchSelfViewByEvent: Map<String, Boolean>
        get() = batchSelfViewByEventMutable.toMap()

    public fun snapshot(): PrivacyScanValidationStateSnapshotV2 =
        PrivacyScanValidationStateSnapshotV2(
            batchSelfViewByEvent = batchSelfViewByEventMutable
                .map { (eventKey, selfViewEnabled) ->
                    PrivacyScanBatchSelfViewStateEntryV2(eventKey, selfViewEnabled)
                }
                .sortedBy { it.eventKey }
        )

    internal fun copyBatchSelfViewState(): LinkedHashMap<String, Boolean> =
        LinkedHashMap(batchSelfViewByEventMutable)

    internal fun replaceBatchSelfViewState(next: Map<String, Boolean>) {
        batchSelfViewByEventMutable.clear()
        batchSelfViewByEventMutable.putAll(next)
    }

    public companion object {
        public const val VERSION: String = "privacy-scan-validation-v2"

        public fun restore(snapshot: PrivacyScanValidationStateSnapshotV2): PrivacyScanValidationStateV2 {
            val state = LinkedHashMap<String, Boolean>()
            snapshot.batchSelfViewByEvent.forEach { entry ->
                state[entry.eventKey] = entry.selfViewEnabled
            }
            return PrivacyScanValidationStateV2(state)
        }
    }
}

public class ValidatedPrivacyScanOutputV2 internal constructor(
    public val output: PrivacyScanOutputV2
)

public class ValidatedPrivacyScanPageV2 internal constructor(
    public val page: PrivacyScanPageV2
) {
    public val summaries: List<PrivacyScanSummaryV2> = page.summaries
    public val outputs: List<ValidatedPrivacyScanOutputV2> = page.outputs.map(::ValidatedPrivacyScanOutputV2)
    public val rawOutputs: List<PrivacyScanOutputV2> = page.outputs
    public val nextCursor: PrivacyScanCursorV1 = page.nextCursor
    public val hasMore: Boolean = page.hasMore
    public val scanSchemaVersion: String = page.scanSchemaVersion
}

public fun PrivacyScanPageV2.validateAfter(
    after: PrivacyScanCursorV1,
    validationState: PrivacyScanValidationStateV2? = null
): PrivacyScanPageV2 {
    validatePrivacyScanPageAfter(after, validationState)
    return this
}

public fun PrivacyScanPageV2.asValidatedAfter(
    after: PrivacyScanCursorV1,
    validationState: PrivacyScanValidationStateV2? = null
): ValidatedPrivacyScanPageV2 {
    validatePrivacyScanPageAfter(after, validationState)
    return ValidatedPrivacyScanPageV2(this)
}

public fun ValidatedPrivacyScanPageV2.toScanPage(): ScanPage = page.toScanPage()

private fun PrivacyScanPageV2.validatePrivacyScanPageAfter(
    after: PrivacyScanCursorV1,
    validationState: PrivacyScanValidationStateV2?
) {
    val requestedOutputLimit = after.outputLimit ?: outputLimit.takeIf { it > 0 }
    val requestedEventLimit = after.eventLimit ?: eventLimit.takeIf { it > 0 }
    val requestedMaxEncodedBytes = after.maxEncodedBytes ?: maxEncodedBytes.takeIf { it > 0 }
    clairveilRequire(requestedOutputLimit == null || outputs.size <= requestedOutputLimit, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan response exceeds requested output limit"
    }
    clairveilRequire(requestedEventLimit == null || scannedEventCount <= requestedEventLimit, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan response exceeds requested event limit"
    }
    clairveilRequire(requestedMaxEncodedBytes == null || encodedBytes <= requestedMaxEncodedBytes, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan response exceeds requested byte limit"
    }

    val summariesByKey = LinkedHashMap<PrivacyScanEventKey, PrivacyScanSummaryV2>()
    var previousSummary: PrivacyScanCursorV1? = null
    summaries.forEach { summary ->
        summary.validatePrivacyScanSummary()
        val cursor = summary.summaryCursor(after.chainId)
        previousSummary?.let { previous ->
            clairveilRequire(cursor.compareTo(previous) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan summaries are not strictly ordered"
            }
        }
        previousSummary = cursor
        val key = keyOf(summary)
        clairveilRequire(key !in summariesByKey, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan summary is duplicated"
        }
        summariesByKey[key] = summary
    }

    var previousOutputCursor = after
    val seenOutputs = LinkedHashSet<Pair<PrivacyScanEventKey, Int>>()
    outputs.forEach { output ->
        val cursor = output.outputCursor(after.chainId)
        clairveilRequire(cursor.compareTo(previousOutputCursor) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan outputs are not strictly ordered after cursor"
        }
        val sameEvent = cursor.height == previousOutputCursor.height &&
            cursor.globalSequence == previousOutputCursor.globalSequence
        clairveilRequire(
            if (sameEvent) cursor.outputIndex == previousOutputCursor.outputIndex + 1 else cursor.outputIndex == 0,
            ClairveilErrorCode.MALFORMED_RESPONSE
        ) {
            "Privacy scan output cursor is not contiguous"
        }
        val key = keyOf(output)
        clairveilRequire(seenOutputs.add(key to output.outputIndex), ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan output cursor is duplicated"
        }
        val summary = summariesByKey[key]
            ?: clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan output has no page summary")
        output.validateAgainst(summary)
        previousOutputCursor = cursor
    }

    val nextBatchSelfViewState = validateBatchSelfViewDisclosurePage(validationState)
    clairveilRequire(nextCursor.compareTo(after) >= 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor regressed"
    }
    validatePrivacyScanNextCursor(after, summariesByKey)
    validateCompletedPrivacyScanPage(after)
    clairveilRequire(!hasMore || nextCursor.compareTo(after) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan has_more page did not advance cursor"
    }
    validationState?.replaceBatchSelfViewState(nextBatchSelfViewState)
}

public data class RecoveredNote(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val source: NoteSource
)

public data class NoteScanResult(
    public val recoveredNotes: List<RecoveredNote>,
    public val spentNullifiers: List<Bytes32>,
    public val latestHeightOrBlock: Long
)

public class ClairveilEventDecryptor(
    private val core: ClairveilCore = ClairveilCore()
) {
    public fun decrypt(events: List<NormalizedPrivacyEvent>, material: PrivacyMaterial): NoteScanResult {
        val notes = mutableListOf<RecoveredNote>()
        val nullifiers = mutableListOf<Bytes32>()
        var latest = 0L
        for (event in events) {
            latest = maxOf(latest, event.heightOrBlock)
            when (event) {
                is NormalizedPrivacyEvent.Deposit -> {
                    recover(event.encryptedNote, event.commitment, event, material)?.let(notes::add)
                }
                is NormalizedPrivacyEvent.ShieldedTransfer -> {
                    nullifiers += event.nullifiers
                    event.encryptedNotes.forEachIndexed { index, encryptedNote ->
                        val commitment = event.commitments.getOrNull(index)
                        if (commitment != null) {
                            recover(encryptedNote, commitment, event, material)?.let(notes::add)
                        }
                    }
                }
                is NormalizedPrivacyEvent.BatchTransfer -> {
                    nullifiers += event.nullifiers
                    event.outputs.forEach { output ->
                        val encryptedNote = runCatching {
                            EncryptedNote.fromEciesBytes(
                                FixedPayloadV1.unwrapEncryptedEnvelope(
                                    output.messageOutput.cipherText,
                                    EncryptedEnvelopeKindV1.TRANSFER_NOTE
                                )
                            )
                        }.getOrNull()
                        if (encryptedNote != null) {
                            recover(encryptedNote, output.messageOutput.commitment, event, material)?.let(notes::add)
                        }
                    }
                }
            }
        }
        return NoteScanResult(
            recoveredNotes = notes,
            spentNullifiers = nullifiers,
            latestHeightOrBlock = latest
        )
    }

    private fun recover(
        encryptedNote: EncryptedNote,
        expectedCommitment: Bytes32,
        event: NormalizedPrivacyEvent,
        material: PrivacyMaterial
    ): RecoveredNote? {
        val note = core.decryptNote(encryptedNote, material) ?: return null
        val commitment = core.noteCommitment(note)
        if (commitment != expectedCommitment) return null
        return RecoveredNote(
            note = note.copy(source = NoteSource(event.heightOrBlock, event.txHash)),
            commitment = commitment,
            source = NoteSource(event.heightOrBlock, event.txHash)
        )
    }
}

private fun PrivacyScanSummaryV2.toNormalizedPrivacyEvent(outputs: List<PrivacyScanOutputV2>): NormalizedPrivacyEvent? {
    val txHashValue = txHashString(txHash)
    return when (eventType.lowercase()) {
        ClairveilProtocol.EVENT_DEPOSIT -> {
            val output = outputs.firstOrNull() ?: return null
            val commitment = output.commitment ?: return null
            val encrypted = runCatching {
                EncryptedNote.fromBytes(
                    FixedPayloadV1.unwrapEncryptedEnvelope(
                        output.encryptedNote,
                        EncryptedEnvelopeKindV1.DEPOSIT_NOTE
                    )
                )
            }.getOrNull() ?: return null
            NormalizedPrivacyEvent.Deposit(
                heightOrBlock = height,
                txHash = txHashValue.ifBlank { txHashString(output.txHash) },
                commitment = commitment,
                encryptedNote = encrypted
            )
        }
        ClairveilProtocol.EVENT_SHIELDED_TRANSFER -> {
            val commitments = outputs.mapNotNull { it.commitment }
            val encryptedNotes = outputs.mapNotNull { output ->
                runCatching {
                    EncryptedNote.fromEciesBytes(
                        FixedPayloadV1.unwrapEncryptedEnvelope(
                            output.ciphertext,
                            EncryptedEnvelopeKindV1.TRANSFER_NOTE
                        )
                    )
                }.getOrNull()
            }
            NormalizedPrivacyEvent.ShieldedTransfer(
                heightOrBlock = height,
                txHash = txHashValue.ifBlank { outputs.firstOrNull()?.txHash?.let(::txHashString).orEmpty() },
                commitments = commitments,
                encryptedNotes = encryptedNotes,
                nullifiers = nullifiers
            )
        }
        ClairveilProtocol.EVENT_BATCH_TRANSFER -> {
            val batchOutputs = outputs.mapNotNull { output ->
                val commitment = output.commitment ?: return@mapNotNull null
                val ciphertext = output.ciphertext.takeIf { it.isNotEmpty() } ?: output.encryptedNote
                if (ciphertext.isEmpty()) return@mapNotNull null
                BatchTransferScanOutput(
                    outputIndex = output.outputIndex,
                    messageOutput = BatchTransferMessageOutput(
                        commitment = commitment,
                        cipherText = ciphertext,
                        viewTag = output.viewTag,
                        userPrivacyPolicy = output.userPrivacyPolicy,
                        userDisclosureMode = output.userDisclosureMode.toUserDisclosureModeWireValue(),
                        userDisclosureDigest = output.userDisclosureDigest,
                        userDisclosureTargetPubKey = output.userDisclosureTargetPubKey,
                        userDisclosurePayload = output.userDisclosurePayload,
                        fullDisclosureDigest = output.fullDisclosureDigest,
                        auditDisclosurePayload = output.auditDisclosurePayload,
                        selfViewDisclosurePayload = output.selfViewDisclosurePayload
                    ),
                    leafIndex = output.leafIndex,
                    leafIndexFound = output.leafIndexFound
                )
            }
            NormalizedPrivacyEvent.BatchTransfer(
                heightOrBlock = height,
                txHash = txHashValue.ifBlank { outputs.firstOrNull()?.txHash?.let(::txHashString).orEmpty() },
                nullifiers = nullifiers,
                outputs = batchOutputs,
                auditKeyId = auditKeyId,
                auditKeyEpoch = auditKeyEpoch,
                auditTargetPubKey = auditTargetPubKey,
                effectId = effectId
            )
        }
        ClairveilProtocol.EVENT_WITHDRAW ->
            NormalizedPrivacyEvent.ShieldedTransfer(
                heightOrBlock = height,
                txHash = txHashValue,
                commitments = emptyList(),
                encryptedNotes = emptyList(),
                nullifiers = nullifiers
            )
        else -> null
    }
}

private fun txHashString(value: ByteArray): String =
    if (value.isEmpty()) "" else "0x${Hex.encode(value)}"

private fun PrivacyScanSummaryV2.summaryCursor(chainId: String): PrivacyScanCursorV1 =
    PrivacyScanCursorV1(chainId = chainId, height = height, globalSequence = globalSequence)

private fun PrivacyScanOutputV2.outputCursor(chainId: String): PrivacyScanCursorV1 =
    PrivacyScanCursorV1(chainId = chainId, height = height, globalSequence = globalSequence, outputIndex = outputIndex)

private fun PrivacyScanSummaryV2.validatePrivacyScanSummary() {
    clairveilRequire(globalSequence > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan summary has invalid cursor"
    }
    clairveilRequire(circuitSetId == ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan summary circuit set mismatch"
    }
    clairveilRequire(payloadVersion == ClairveilProtocol.FIXED_PAYLOAD_VERSION, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan summary payload version mismatch"
    }
    clairveilRequire(txHash.isEmpty() || txHash.size == Bytes32.SIZE, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan summary tx hash must be empty or 32 bytes"
    }
    when (eventType.lowercase()) {
        ClairveilProtocol.EVENT_DEPOSIT -> {
            clairveilRequire(outputCount == 1 && nullifiers.isEmpty() && effectId.isEmpty(), ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan deposit summary is malformed"
            }
            validateNoAuditSummarySentinel()
        }
        ClairveilProtocol.EVENT_SHIELDED_TRANSFER -> {
            clairveilRequire(outputCount == 2 && nullifiers.size == 2 && effectId.isEmpty(), ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan 2x2 transfer summary is malformed"
            }
            validateNullifierList()
            clairveilRequire(auditKeyId.isEmpty() && auditKeyEpoch == 0L, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan transfer summary audit id sentinel is malformed"
            }
            requireCanonicalPoint(auditTargetPubKey, "transfer summary audit target")
        }
        ClairveilProtocol.EVENT_BATCH_TRANSFER -> {
            clairveilRequire(
                outputCount in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS &&
                    effectId.size == Bytes32.SIZE &&
                    !effectId.isAllZero(),
                ClairveilErrorCode.MALFORMED_RESPONSE
            ) {
                "Privacy scan batch summary is malformed"
            }
            clairveilRequire(
                nullifiers.size in 1..ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS,
                ClairveilErrorCode.MALFORMED_RESPONSE
            ) {
                "Privacy scan batch summary nullifier count is malformed"
            }
            validateNullifierList()
            clairveilRequire(isAuditKeyIdV1(auditKeyId) && auditKeyEpoch > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan batch summary audit identity is malformed"
            }
            requireCanonicalPoint(auditTargetPubKey, "batch summary audit target")
        }
        ClairveilProtocol.EVENT_WITHDRAW -> {
            clairveilRequire(outputCount == 0 && nullifiers.size == 1 && effectId.isEmpty(), ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan withdraw summary is malformed"
            }
            validateNullifierList()
            validateNoAuditSummarySentinel()
        }
        else -> clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Unsupported privacy scan event type $eventType")
    }
}

private fun PrivacyScanOutputV2.validateAgainst(summary: PrivacyScanSummaryV2) {
    clairveilRequire(outputIndex < summary.outputCount, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan output index exceeds summary output count"
    }
    clairveilRequire(eventType == summary.eventType && height == summary.height && globalSequence == summary.globalSequence, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan output event identity mismatch"
    }
    clairveilRequire(txHash.contentEquals(summary.txHash) && effectId.contentEquals(summary.effectId), ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan output tx/effect identity mismatch"
    }
    clairveilRequire(
        circuitSetId == summary.circuitSetId &&
            payloadVersion == summary.payloadVersion &&
            scanSchemaVersion == summary.scanSchemaVersion,
        ClairveilErrorCode.MALFORMED_RESPONSE
    ) {
        "Privacy scan output version identity mismatch"
    }
    clairveilRequire(
        auditKeyId == summary.auditKeyId &&
            auditKeyEpoch == summary.auditKeyEpoch &&
            auditTargetPubKey.contentEquals(summary.auditTargetPubKey),
        ClairveilErrorCode.MALFORMED_RESPONSE
    ) {
        "Privacy scan output audit identity mismatch"
    }
    val outputCommitment = commitment
        ?: clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan output commitment is missing")
    outputCommitment.requireCanonicalField("Privacy scan output commitment", nonZero = true)
    clairveilRequire(leafIndexFound, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan output leaf index is absent"
    }

    when (eventType.lowercase()) {
        ClairveilProtocol.EVENT_DEPOSIT -> {
            clairveilRequire(ciphertext.isEmpty() && viewTag.isEmpty(), ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan deposit ciphertext sentinel mismatch"
            }
            requireEnvelope(encryptedNote, EncryptedEnvelopeKindV1.DEPOSIT_NOTE, "deposit note")
            validateEmptyDisclosureFraming("deposit")
        }
        ClairveilProtocol.EVENT_SHIELDED_TRANSFER -> {
            clairveilRequire(encryptedNote.isEmpty() && viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan transfer framing mismatch"
            }
            requireEnvelope(ciphertext, EncryptedEnvelopeKindV1.TRANSFER_NOTE, "transfer note")
            if (outputIndex == 1) {
                validateEmptyDisclosureFraming("transfer change")
            } else {
                validateActiveDisclosureFraming("transfer")
            }
        }
        ClairveilProtocol.EVENT_BATCH_TRANSFER -> {
            clairveilRequire(encryptedNote.isEmpty() && viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan batch transfer framing mismatch"
            }
            requireEnvelope(ciphertext, EncryptedEnvelopeKindV1.TRANSFER_NOTE, "batch transfer note")
            validateActiveDisclosureFraming("batch")
        }
    }
}

private fun PrivacyScanSummaryV2.validateNoAuditSummarySentinel() {
    clairveilRequire(auditKeyId.isEmpty() && auditKeyEpoch == 0L && auditTargetPubKey.isEmpty(), ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan $eventType summary audit sentinel is malformed"
    }
}

private fun PrivacyScanSummaryV2.validateNullifierList() {
    clairveilRequire(
        nullifiers.distinct().size == nullifiers.size,
        ClairveilErrorCode.MALFORMED_RESPONSE
    ) {
        "Privacy scan $eventType summary nullifiers are malformed"
    }
    nullifiers.forEach { nullifier ->
        nullifier.requireCanonicalField("Privacy scan $eventType summary nullifier", nonZero = true)
    }
}

private fun PrivacyScanPageV2.validatePrivacyScanNextCursor(
    after: PrivacyScanCursorV1,
    summariesByKey: Map<PrivacyScanEventKey, PrivacyScanSummaryV2>
) {
    if (outputs.isEmpty()) {
        if (nextCursor.compareTo(after) > 0 && after.eventTypes.none { it.isNotBlank() }) {
            validateZeroOutputCursorAdvance(after, nextCursor, summariesByKey)
        }
        return
    }

    val last = outputs.last()
    val lastCursor = last.outputCursor(after.chainId)
    when (nextCursor.compareTo(lastCursor)) {
        -1 -> clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan next cursor precedes last output")
        0 -> return
    }
    val lastSummary = summariesByKey[keyOf(last)]
    clairveilRequire(lastSummary != null && last.outputIndex + 1 == lastSummary.outputCount, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advances past an incomplete output event"
    }
    validateZeroOutputCursorAdvance(lastCursor, nextCursor, summariesByKey)
}

private fun PrivacyScanPageV2.validateCompletedPrivacyScanPage(after: PrivacyScanCursorV1) {
    if (hasMore) return
    val outputsByEvent = outputs
        .groupBy(::keyOf)
        .mapValues { (_, eventOutputs) -> eventOutputs.map { it.outputIndex }.toSet() }
    val afterEvent = after.copy(outputIndex = 0)
    summaries.forEach { summary ->
        val summaryCursor = summary.summaryCursor(after.chainId)
        val comparison = summaryCursor.compareTo(afterEvent)
        clairveilRequire(comparison >= 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan completed page includes a summary before the cursor"
        }
        var firstRequiredIndex = 0
        if (comparison == 0) {
            if (after.outputIndex >= summary.outputCount - 1) return@forEach
            firstRequiredIndex = after.outputIndex + 1
        }
        val returned = outputsByEvent[keyOf(summary)].orEmpty()
        for (outputIndex in firstRequiredIndex until summary.outputCount) {
            clairveilRequire(outputIndex in returned, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan completed page omits an output from a summarized event"
            }
        }
    }
}

private fun PrivacyScanPageV2.validateBatchSelfViewDisclosurePage(
    validationState: PrivacyScanValidationStateV2?
): LinkedHashMap<String, Boolean> {
    val next = validationState?.copyBatchSelfViewState() ?: LinkedHashMap()
    outputs.forEach { output ->
        if (output.eventType.lowercase() != ClairveilProtocol.EVENT_BATCH_TRANSFER) return@forEach
        val key = output.validationEventKey()
        val selfViewEnabled = output.selfViewDisclosurePayload.isNotEmpty()
        val previous = next[key]
        clairveilRequire(previous == null || previous == selfViewEnabled, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan batch self-view disclosure must be all-or-none"
        }
        next[key] = selfViewEnabled
    }
    summaries.forEach { summary ->
        if (summary.eventType.lowercase() != ClairveilProtocol.EVENT_BATCH_TRANSFER) return@forEach
        val key = summary.validationEventKey()
        if (outputs.any { keyOf(it) == keyOf(summary) && it.outputIndex == summary.outputCount - 1 }) {
            next.remove(key)
        }
    }
    return next
}

private fun PrivacyScanPageV2.validateZeroOutputCursorAdvance(
    from: PrivacyScanCursorV1,
    next: PrivacyScanCursorV1,
    summariesByKey: Map<PrivacyScanEventKey, PrivacyScanSummaryV2>
) {
    clairveilRequire(next.outputIndex == 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advance is not an event boundary"
    }
    val fromEvent = from.copy(outputIndex = 0)
    val nextEvent = next.copy(outputIndex = 0)
    clairveilRequire(nextEvent.compareTo(fromEvent) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advance is not an event boundary"
    }
    val nextSummary = summariesByKey[PrivacyScanEventKey(next.height, next.globalSequence)]
    clairveilRequire(nextSummary != null && nextSummary.outputCount == 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advance lacks a zero-output summary"
    }
    summaries.forEach { summary ->
        val cursor = summary.summaryCursor(from.chainId)
        if (cursor.compareTo(fromEvent) > 0 && cursor.compareTo(nextEvent) <= 0) {
            clairveilRequire(summary.outputCount == 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan next cursor skips an output-bearing summary"
            }
        }
    }
}

private fun PrivacyScanOutputV2.validateEmptyDisclosureFraming(label: String) {
    clairveilRequire(
        userPrivacyPolicy == 0 &&
            userDisclosureMode.isBlank() &&
            userDisclosureDigest.isEmpty() &&
            userDisclosureTargetPubKey.isEmpty() &&
            userDisclosurePayload.isEmpty() &&
            fullDisclosureDigest.isEmpty() &&
            auditDisclosurePayload.isEmpty() &&
            selfViewDisclosurePayload.isEmpty(),
        ClairveilErrorCode.MALFORMED_RESPONSE
    ) {
        "Privacy scan $label disclosure sentinel mismatch"
    }
}

private fun PrivacyScanOutputV2.validateActiveDisclosureFraming(label: String) {
    clairveilRequire(userPrivacyPolicy in 0..TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan $label user privacy policy is invalid"
    }
    fullDisclosureDigest.requireCanonicalField("Privacy scan $label full disclosure digest", nonZero = true)
    requireEnvelope(auditDisclosurePayload, EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE, "$label audit disclosure")
    if (selfViewDisclosurePayload.isNotEmpty()) {
        requireEnvelope(selfViewDisclosurePayload, EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE, "$label self-view disclosure")
    }
    when {
        userPrivacyPolicy == TransferDisclosurePolicy.ALL_PRIVATE.wireValue -> {
            clairveilRequire(
                userDisclosureMode.toUserDisclosureModeWireValue() == UserDisclosureMode.NONE.wireValue &&
                    userDisclosureDigest.isEmpty() &&
                    userDisclosureTargetPubKey.isEmpty() &&
                    userDisclosurePayload.isEmpty(),
                ClairveilErrorCode.MALFORMED_RESPONSE
            ) {
                "Privacy scan all-private $label disclosure framing mismatch"
            }
        }
        userDisclosureMode.toUserDisclosureModeWireValue() == UserDisclosureMode.PUBLIC.wireValue -> {
            userDisclosureDigest.requireCanonicalField("Privacy scan $label user disclosure digest", nonZero = true)
            clairveilRequire(
                userDisclosureTargetPubKey.isEmpty() &&
                    FixedPayloadV1.isDisclosurePlaintextV1(userDisclosurePayload),
                ClairveilErrorCode.MALFORMED_RESPONSE
            ) {
                "Privacy scan public $label disclosure framing mismatch"
            }
            validatePublicDisclosurePlaintext(label)
        }
        userDisclosureMode.toUserDisclosureModeWireValue() == UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue -> {
            userDisclosureDigest.requireCanonicalField("Privacy scan $label user disclosure digest", nonZero = true)
            requireCanonicalPoint(userDisclosureTargetPubKey, "$label user disclosure target")
            requireEnvelope(userDisclosurePayload, EncryptedEnvelopeKindV1.USER_DISCLOSURE, "$label user disclosure")
        }
        else -> clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan $label user disclosure mode is invalid")
    }
}

private fun PrivacyScanOutputV2.validatePublicDisclosurePlaintext(label: String) {
    val outputCommitment = commitment
        ?: clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan public $label commitment is missing")
    val plaintext = runCatching { FixedPayloadV1.decodeDisclosurePlaintextV1(userDisclosurePayload) }
        .getOrElse { error ->
            clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid privacy scan public $label disclosure plaintext", error)
        }
    val policy = runCatching { TransferDisclosurePolicy.fromWireValue(userPrivacyPolicy) }
        .getOrElse { error ->
            clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid privacy scan public $label disclosure policy", error)
        }
    val commitmentValue = outputCommitment.requireCanonicalField("Privacy scan public $label output commitment", nonZero = true)
    clairveilRequire(
        plaintext.plane == DisclosurePlaintextPlane.USER &&
            plaintext.outputIndex == outputIndex &&
            plaintext.policy == userPrivacyPolicy.toLong() &&
            plaintext.commitment == commitmentValue,
        ClairveilErrorCode.MALFORMED_RESPONSE
    ) {
        "Privacy scan public $label disclosure metadata does not match output"
    }
    val digest = when (eventType.lowercase()) {
        ClairveilProtocol.EVENT_BATCH_TRANSFER -> BatchTransferContractsV1.userDisclosureDigest(
            outputIndex = plaintext.outputIndex,
            commitment = plaintext.commitment,
            policy = policy,
            selectedAmount = plaintext.amount,
            selectedFromSpendX = plaintext.senderSpendKeyX,
            selectedFromSpendY = plaintext.senderSpendKeyY,
            selectedFromViewX = plaintext.senderViewKeyX,
            selectedFromViewY = plaintext.senderViewKeyY,
            selectedToSpendX = plaintext.recipientSpendKeyX,
            selectedToSpendY = plaintext.recipientSpendKeyY,
            selectedToViewX = plaintext.recipientViewKeyX,
            selectedToViewY = plaintext.recipientViewKeyY,
            assetId = plaintext.assetId,
            blinding = plaintext.disclosureBlinding
        )
        else -> ClairveilIntentV1.userDisclosureDigestRaw(
            outputIndex = plaintext.outputIndex,
            commitment = plaintext.commitment,
            policy = policy,
            selectedAmount = plaintext.amount,
            selectedAssetId = plaintext.assetId,
            selectedFromSpendX = plaintext.senderSpendKeyX,
            selectedFromSpendY = plaintext.senderSpendKeyY,
            selectedFromViewX = plaintext.senderViewKeyX,
            selectedFromViewY = plaintext.senderViewKeyY,
            selectedToSpendX = plaintext.recipientSpendKeyX,
            selectedToSpendY = plaintext.recipientSpendKeyY,
            selectedToViewX = plaintext.recipientViewKeyX,
            selectedToViewY = plaintext.recipientViewKeyY,
            blinding = plaintext.disclosureBlinding
        )
    }
    clairveilRequire(GoClairveilCompat.canonicalBytes(digest).contentEquals(userDisclosureDigest), ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan public $label disclosure digest does not match plaintext"
    }
}

private fun requireEnvelope(
    value: ByteArray,
    expectedKind: EncryptedEnvelopeKindV1,
    label: String
) {
    runCatching { FixedPayloadV1.unwrapEncryptedEnvelope(value, expectedKind) }
        .getOrElse { error ->
            clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid privacy scan $label envelope", error)
        }
}

private fun requireCanonicalPoint(value: ByteArray, label: String) {
    val point = runCatching { GoClairveilCompat.decodePoint(value) }
        .getOrElse { error -> clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid privacy scan $label", error) }
    clairveilRequire(GoClairveilCompat.encodePoint(point).contentEquals(value), ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Invalid privacy scan $label canonical encoding"
    }
    clairveilRequire(point.x.signum() != 0 || point.y != BigInteger.ONE, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Invalid privacy scan $label identity point"
    }
}

private fun ByteArray.isAllZero(): Boolean = all { it.toInt() == 0 }

private fun Bytes32.requireCanonicalField(label: String, nonZero: Boolean = false): BigInteger =
    toByteArray().requireCanonicalField(label, nonZero)

private fun ByteArray.requireCanonicalField(label: String, nonZero: Boolean = false): BigInteger {
    clairveilRequire(size == Bytes32.SIZE, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "$label must be ${Bytes32.SIZE} bytes"
    }
    val value = BigInteger(1, this)
    clairveilRequire(value < GoClairveilCompat.fieldModulus, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "$label must be a canonical BN254 field element"
    }
    clairveilRequire(!nonZero || value.signum() > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "$label must be non-zero"
    }
    return value
}

private fun isAuditKeyIdV1(value: String): Boolean {
    if (value.length !in 1..64) return false
    val first = value.first()
    if (!first.isLowercaseAsciiLetterOrDigit()) return false
    return value.all { it.isLowercaseAsciiLetterOrDigit() || it == '.' || it == '_' || it == '-' }
}

private fun requirePrivacyScanValidationEventKey(value: String) {
    val parts = value.split("/")
    clairveilRequire(parts.size == 2, ClairveilErrorCode.INVALID_CURSOR) {
        "Privacy scan validation event key is invalid"
    }
    val height = parts[0].toLongOrNull()
    val sequence = parts[1].toLongOrNull()
    clairveilRequire(
        height != null && height >= 0 &&
            sequence != null && sequence > 0 &&
            parts[0] == height.toString() &&
            parts[1] == sequence.toString(),
        ClairveilErrorCode.INVALID_CURSOR
    ) {
        "Privacy scan validation event key is invalid"
    }
}

private fun PrivacyScanSummaryV2.validationEventKey(): String = "$height/$globalSequence"

private fun PrivacyScanOutputV2.validationEventKey(): String = "$height/$globalSequence"

private fun Char.isLowercaseAsciiLetterOrDigit(): Boolean =
    this in 'a'..'z' || this in '0'..'9'

private fun String.toUserDisclosureModeWireValue(): Int =
    when (trim().lowercase()) {
        "", "0", "none", "user_disclosure_mode_none" -> UserDisclosureMode.NONE.wireValue
        "1", "public", "user_disclosure_mode_public" -> UserDisclosureMode.PUBLIC.wireValue
        "2", "recipient-encrypted", "recipient_encrypted", "user_disclosure_mode_recipient_encrypted" ->
            UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue
        else -> ClairveilErrorCode.INVALID_EVENT.let {
            throw ClairveilException(it, "Unsupported user disclosure mode in privacy scan output: $this")
        }
    }

public fun PrivacyScanPageV2.toScanPage(): ScanPage {
    val summariesByEvent = summaries.associateBy { it.height to it.globalSequence }
    val outputsByEvent = outputs.groupBy { it.height to it.globalSequence }
    val events = summaries.mapNotNull { summary ->
        val eventOutputs = outputsByEvent[summary.height to summary.globalSequence].orEmpty()
            .sortedBy { it.outputIndex }
        summary.toNormalizedPrivacyEvent(eventOutputs)
    }
    val extraOutputEvents = outputsByEvent
        .filterKeys { it !in summariesByEvent }
        .values
        .mapNotNull { group ->
            val first = group.minByOrNull { it.outputIndex } ?: return@mapNotNull null
            PrivacyScanSummaryV2(
                globalSequence = first.globalSequence,
                height = first.height,
                txHash = first.txHash,
                eventType = first.eventType,
                outputCount = group.size,
                scanSchemaVersion = first.scanSchemaVersion
            ).toNormalizedPrivacyEvent(group.sortedBy { it.outputIndex })
        }
    return ScanPage(
        events = events + extraOutputEvents,
        nextCursor = nextCursor.toLegacyScanCursor(),
        hasMore = hasMore
    )
}

public class PrivacyScanPageAccumulator {
    private val summariesByEvent = LinkedHashMap<PrivacyScanEventKey, PrivacyScanSummaryV2>()
    private val outputsByEvent = LinkedHashMap<PrivacyScanEventKey, LinkedHashMap<Int, PrivacyScanOutputV2>>()

    public fun accept(page: ValidatedPrivacyScanPageV2): ScanPage =
        acceptRaw(page.page)

    @Deprecated(
        message = "Pass ValidatedPrivacyScanPageV2 from PrivacyScanPageV2.asValidatedAfter before accumulating typed scan pages."
    )
    public fun accept(page: PrivacyScanPageV2): ScanPage =
        acceptRaw(page)

    private fun acceptRaw(page: PrivacyScanPageV2): ScanPage {
        page.summaries.forEach { summary ->
            summariesByEvent[keyOf(summary)] = summary
        }
        page.outputs.forEach { output ->
            outputsByEvent
                .getOrPut(keyOf(output)) { LinkedHashMap() }[output.outputIndex] = output
        }

        val events = mutableListOf<NormalizedPrivacyEvent>()
        val completedKeys = mutableListOf<PrivacyScanEventKey>()
        summariesByEvent.forEach { (key, summary) ->
            val eventOutputs = outputsByEvent[key].orEmpty().values.sortedBy { it.outputIndex }
            val complete = summary.outputCount == 0 || eventOutputs.size >= summary.outputCount
            if (complete) {
                summary.toNormalizedPrivacyEvent(eventOutputs)?.let(events::add)
                completedKeys += key
            }
        }
        completedKeys.forEach { key ->
            summariesByEvent.remove(key)
            outputsByEvent.remove(key)
        }
        if (!page.hasMore && (summariesByEvent.isNotEmpty() || outputsByEvent.isNotEmpty())) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Privacy scan v2 ended with incomplete event outputs"
            )
        }
        return ScanPage(
            events = events,
            nextCursor = page.nextCursor.toLegacyScanCursor(),
            hasMore = page.hasMore
        )
    }
}

private data class PrivacyScanEventKey(
    val height: Long,
    val globalSequence: Long
)

private fun keyOf(summary: PrivacyScanSummaryV2): PrivacyScanEventKey =
    PrivacyScanEventKey(summary.height, summary.globalSequence)

private fun keyOf(output: PrivacyScanOutputV2): PrivacyScanEventKey =
    PrivacyScanEventKey(output.height, output.globalSequence)

public fun PrivacyScanCursorV1.toLegacyScanCursor(): ScanCursor =
    ScanCursor(
        chainId = chainId,
        heightOrBlock = height,
        sequence = globalSequence,
        limit = outputLimit,
        eventTypes = eventTypes
    )

public fun ScanCursor.toPrivacyScanCursorV1(
    outputIndex: Int = 0,
    outputLimit: Int? = limit,
    eventLimit: Int? = limit,
    maxEncodedBytes: Long? = null
): PrivacyScanCursorV1 =
    PrivacyScanCursorV1(
        chainId = chainId,
        height = heightOrBlock,
        globalSequence = sequence,
        outputIndex = outputIndex,
        outputLimit = outputLimit,
        eventLimit = eventLimit,
        maxEncodedBytes = maxEncodedBytes,
        eventTypes = eventTypes
    )
