package io.clairveil.core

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

    public fun accept(page: PrivacyScanPageV2): ScanPage {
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
